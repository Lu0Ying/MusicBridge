package com.musicbridge.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.catalog.JdbcCatalogRepository;
import com.musicbridge.library.JdbcLibraryRepository;
import com.musicbridge.library.LibraryPage;
import com.musicbridge.library.LibraryService;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.recognition.JdbcRecognitionRepository;
import com.musicbridge.recognition.MusicEventWriter;
import com.musicbridge.recognition.RecognitionApiException;
import com.musicbridge.recognition.RecognitionCandidateRecord;
import com.musicbridge.recognition.RecognitionConfirmCommand;
import com.musicbridge.recognition.RecognitionConfirmResult;
import com.musicbridge.recognition.RecognitionConfirmService;
import com.musicbridge.recognition.RecognitionTaskRecord;
import com.musicbridge.recognition.RecognitionTaskStatus;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 确认写入 + 曲库读取的真实 MySQL 往返测试：四层写入、事件幂等、两用户隔离、空库。
 */
@EnabledIfEnvironmentVariable(named = "MB_RUN_MYSQL_IT", matches = "true")
class LibraryConfirmMySqlTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    private static final String TASK_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String CANDIDATE_ID = "11111111-1111-4111-8111-111111111111";

    private static JdbcTemplate jdbcTemplate;
    private static JdbcRecognitionRepository recognitionRepository;
    private static RecognitionConfirmService confirmService;
    private static LibraryService libraryService;

    @BeforeAll
    static void prepareDatabase() {
        String url = requireEnv("MYSQL_TEST_URL");
        String user = requireEnv("MYSQL_TEST_USER");
        String password = System.getenv().getOrDefault("MYSQL_TEST_PASSWORD", "");

        Flyway flyway = Flyway.configure().dataSource(url, user, password)
                .locations("classpath:db/migration")
                .cleanDisabled(false)
                .load();
        flyway.clean();
        flyway.migrate();

        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, user, password);
        jdbcTemplate = new JdbcTemplate(dataSource);
        ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

        recognitionRepository = new JdbcRecognitionRepository(jdbcTemplate, objectMapper);
        JdbcCatalogRepository catalogRepository = new JdbcCatalogRepository(jdbcTemplate, objectMapper);
        MusicEventWriter eventWriter = new MusicEventWriter(jdbcTemplate, objectMapper, clock);
        confirmService = new RecognitionConfirmService(recognitionRepository, catalogRepository,
                eventWriter, clock);
        libraryService = new LibraryService(new JdbcLibraryRepository(jdbcTemplate, objectMapper));
    }

    @BeforeEach
    void resetData() {
        jdbcTemplate.update("DELETE FROM music_event");
        jdbcTemplate.update("DELETE FROM recognition_candidate");
        jdbcTemplate.update("DELETE FROM recognition_task");
        jdbcTemplate.update("DELETE FROM user_library");
        jdbcTemplate.update("DELETE FROM external_ref");
        jdbcTemplate.update("DELETE FROM release_track");
        jdbcTemplate.update("DELETE FROM `release`");
        jdbcTemplate.update("DELETE FROM recording");
        jdbcTemplate.update("DELETE FROM work");
    }

    @Test
    void mockProviderTaskIsRejectedAndWritesNoRowInAnyTable() {
        // Provider 标识为 mock-*，用于验证服务端防护；本测试不涉及任何真实识别调用
        givenSucceededTask("mock-recognition");

        for (int attempt = 0; attempt < 2; attempt++) {
            RecognitionApiException error = assertThrows(RecognitionApiException.class,
                    () -> confirmService.confirm("user-1", TASK_ID,
                            new RecognitionConfirmCommand(CANDIDATE_ID, true)));
            assertEquals(403, error.status().value());
            assertEquals("MOCK_RESULT_NOT_CONFIRMABLE", error.code());
        }

        // 逐表核对：拒绝后不得新增任何曲库记录或确认类事件
        assertEquals(0, count("work"));
        assertEquals(0, count("recording"));
        assertEquals(0, count("external_ref"));
        assertEquals(0, count("user_library"));
        assertEquals(0, count("music_event"));
        assertEquals(0, eventCount("CONFIRMED"));
        assertEquals(0, eventCount("ADDED_TO_LIBRARY"));
        // 候选仍未被关联，任务状态保持 SUCCEEDED（拒绝不改变状态，重复请求依然被拒）
        assertNull(jdbcTemplate.queryForObject(
                "SELECT recording_id FROM recognition_candidate WHERE id = ?", String.class, CANDIDATE_ID));
        assertEquals("SUCCEEDED", jdbcTemplate.queryForObject(
                "SELECT status FROM recognition_task WHERE id = ?", String.class, TASK_ID));
        assertEquals(0, libraryService.page("user-1", 0, 20).totalElements());
    }

    @Test
    void confirmWritesFourLayersThenReadReturnsFullStructure() {
        givenSucceededTask();

        RecognitionConfirmResult result = confirmService.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, true));

        assertNotNull(result.recordingId());
        assertEquals(1, count("work"));
        assertEquals(1, count("recording"));
        assertEquals(2, count("external_ref"));
        assertEquals(1, count("user_library"));
        assertEquals(result.recordingId(), jdbcTemplate.queryForObject(
                "SELECT recording_id FROM recognition_candidate WHERE id = ?", String.class, CANDIDATE_ID));

        LibraryPage page = libraryService.page("user-1", 0, 20);
        assertEquals(1, page.items().size());
        assertEquals(result.recordingId(), page.items().get(0).row().recordingId());
        assertEquals(Map.of("MBID", "mb-1", "ISRC", "isrc-1"), page.items().get(0).externalIds());
        assertNull(page.items().get(0).row().releaseTrackId());
        assertNull(page.items().get(0).row().releaseId());

        jdbcTemplate.update("INSERT INTO `release` (id, title, release_date, country, status, medium_format, "
                + "source_provider, source_record_id, retrieved_at) "
                + "VALUES ('release-1', '叶惠美', '2003-07-31', 'TW', 'OFFICIAL', 'CD', 'LOCAL', 'release-1', NOW(3))");
        jdbcTemplate.update("INSERT INTO release_track (id, release_id, recording_id, disc_number, "
                + "track_number, position, duration_ms) VALUES ('track-1', 'release-1', ?, 1, 3, 3, 269000)",
                result.recordingId());

        LibraryPage withRelease = libraryService.page("user-1", 0, 20);
        assertEquals("track-1", withRelease.items().get(0).row().releaseTrackId());
        assertEquals("release-1", withRelease.items().get(0).row().releaseId());
        assertEquals("叶惠美", withRelease.items().get(0).row().releaseTitle());

        assertEquals(0, libraryService.page("user-2", 0, 20).totalElements());
    }

    @Test
    void confirmIsIdempotentInDatabase() {
        givenSucceededTask();

        RecognitionConfirmResult first = confirmService.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, true));
        RecognitionConfirmResult second = confirmService.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, true));

        assertEquals(first.recordingId(), second.recordingId());
        assertEquals(first.confirmedAt(), second.confirmedAt());
        assertEquals(1, count("work"));
        assertEquals(1, count("recording"));
        assertEquals(1, count("user_library"));
        assertEquals(1, eventCount("CONFIRMED"));
        assertEquals(1, eventCount("ADDED_TO_LIBRARY"));
    }

    @Test
    void twoUsersLibrariesAreStrictlyIsolated() {
        givenLibraryEntry("user-a", "rec-a", "work-a", "A 的歌");
        givenLibraryEntry("user-b", "rec-b", "work-b", "B 的歌");

        LibraryPage pageA = libraryService.page("user-a", 0, 20);
        LibraryPage pageB = libraryService.page("user-b", 0, 20);

        assertEquals(1, pageA.items().size());
        assertEquals("rec-a", pageA.items().get(0).row().recordingId());
        assertEquals(1, pageB.items().size());
        assertEquals("rec-b", pageB.items().get(0).row().recordingId());
        assertNotEquals(pageA.items().get(0).row().recordingId(),
                pageB.items().get(0).row().recordingId());
    }

    @Test
    void emptyLibraryReturnsEmptyPage() {
        LibraryPage page = libraryService.page("user-empty", 0, 20);

        assertEquals(0, page.totalElements());
        assertEquals(0, page.totalPages());
        assertEquals(List.of(), page.items());
    }

    private void givenSucceededTask() {
        // Provider 标识只用字符串 "audd" 代表“非 Mock Provider 任务”，
        // 本测试不发起任何真实识别请求（测试替身，不是真实 Provider 验证）。
        givenSucceededTask("audd");
    }

    private void givenSucceededTask(String providerId) {
        recognitionRepository.insertTask(new RecognitionTaskRecord(TASK_ID, "user-1",
                RecognitionInputType.AUDIO_FINGERPRINT, null, null, "f".repeat(64), "dedupe", null,
                RecognitionTaskStatus.PENDING, null, 0, null, null, 0, 0, "trace",
                NOW, null, null, NOW.plusSeconds(86_400)));
        recognitionRepository.markRunning(TASK_ID, NOW);
        recognitionRepository.markTerminal(TASK_ID, RecognitionTaskStatus.SUCCEEDED,
                providerId, 1, null, null, 1, 0, NOW);
        recognitionRepository.insertCandidates(List.of(new RecognitionCandidateRecord(CANDIDATE_ID,
                TASK_ID, 0, "晴天", List.of("周杰伦"), "叶惠美", 269_000, null,
                new BigDecimal("0.920"), Map.of("MBID", "mb-1", "ISRC", "isrc-1"), null, NOW)));
    }

    private void givenLibraryEntry(String userId, String recordingId, String workId, String title) {
        jdbcTemplate.update("INSERT INTO work (id, title, source_provider, retrieved_at) "
                + "VALUES (?, ?, 'LOCAL', NOW(3))", workId, title);
        jdbcTemplate.update("INSERT INTO recording (id, work_id, title, source_provider, source_record_id, "
                + "retrieved_at) VALUES (?, ?, ?, 'LOCAL', ?, NOW(3))", recordingId, workId, title, recordingId);
        jdbcTemplate.update("INSERT INTO user_library (id, user_id, recording_id, added_at, source, favorite) "
                + "VALUES (?, ?, ?, NOW(3), 'RECOGNITION', 0)", "lib-" + userId, userId, recordingId);
    }

    private int count(String table) {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return count == null ? 0 : count;
    }

    private int eventCount(String eventType) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM music_event WHERE event_type = ?", Integer.class, eventType);
        return count == null ? 0 : count;
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("缺少环境变量: " + name);
        }
        return value;
    }
}
