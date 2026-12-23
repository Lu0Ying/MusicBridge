package com.musicbridge.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.catalog.JdbcCatalogRepository;
import com.musicbridge.library.JdbcLibraryRepository;
import com.musicbridge.library.LibraryEntry;
import com.musicbridge.library.LibraryPage;
import com.musicbridge.library.LibraryService;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.recognition.JdbcRecognitionHistoryRepository;
import com.musicbridge.recognition.JdbcRecognitionRepository;
import com.musicbridge.recognition.MusicEventWriter;
import com.musicbridge.recognition.RecognitionApiException;
import com.musicbridge.recognition.RecognitionCandidateRecord;
import com.musicbridge.recognition.RecognitionConfirmCommand;
import com.musicbridge.recognition.RecognitionConfirmResult;
import com.musicbridge.recognition.RecognitionConfirmService;
import com.musicbridge.recognition.RecognitionHistoryService;
import com.musicbridge.recognition.RecognitionTaskRecord;
import com.musicbridge.recognition.RecognitionTaskStatus;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.web.InvalidRequestException;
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
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 确认写入 + 曲库读取的真实 MySQL 往返测试：四层写入（含本地占位发行）、事件幂等、
 * 详情读取、两用户隔离、空库。
 */
@EnabledIfEnvironmentVariable(named = "MB_RUN_MYSQL_IT", matches = "true")
class LibraryConfirmMySqlTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    private static final String TASK_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String CANDIDATE_ID = "11111111-1111-4111-8111-111111111111";
    private static final String MISSING_RECORDING_ID = "33333333-3333-4333-8333-333333333333";
    private static final String NON_PLACEHOLDER_RECORDING_ID = "44444444-4444-4444-8444-444444444444";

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
        RecognitionHistoryService historyService = new RecognitionHistoryService(
                new JdbcRecognitionHistoryRepository(jdbcTemplate, objectMapper), clock);
        confirmService = new RecognitionConfirmService(recognitionRepository, catalogRepository,
                eventWriter, historyService, clock);
        libraryService = new LibraryService(new JdbcLibraryRepository(jdbcTemplate, objectMapper));
    }

    @BeforeEach
    void resetData() {
        jdbcTemplate.update("DELETE FROM recognition_history");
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
        givenSucceededTask("mock-recognition", "叶惠美", LocalDate.parse("2003-07-31"));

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
        assertEquals(0, count("`release`"));
        assertEquals(0, count("release_track"));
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
    void confirmWritesPlaceholderReleaseAndReadReturnsFullStructure() {
        givenSucceededTask("audd", "叶惠美", LocalDate.parse("2003-07-31"));

        RecognitionConfirmResult result = confirmService.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, true));

        assertNotNull(result.recordingId());
        assertEquals(1, count("work"));
        assertEquals(1, count("recording"));
        assertEquals(1, count("`release`"));
        assertEquals(1, count("release_track"));
        assertEquals(2, count("external_ref"));
        assertEquals(1, count("user_library"));
        assertEquals(result.recordingId(), jdbcTemplate.queryForObject(
                "SELECT recording_id FROM recognition_candidate WHERE id = ?", String.class, CANDIDATE_ID));

        // 占位发行必须显式标记，且不写任何“外部已核实”的特征值
        Map<String, Object> release = jdbcTemplate.queryForMap(
                "SELECT id, title, release_date, is_local_placeholder, source_provider, source_record_id, "
                        + "status, country, medium_format, mb_release_id FROM `release`");
        String releaseId = (String) release.get("id");
        assertEquals("叶惠美", release.get("title"));
        assertEquals(LocalDate.parse("2003-07-31"), ((java.sql.Date) release.get("release_date")).toLocalDate());
        // MySQL Connector/J 默认把 TINYINT(1) 映射为 Boolean
        assertEquals(Boolean.TRUE, release.get("is_local_placeholder"));
        assertEquals("LOCAL", release.get("source_provider"));
        assertEquals(CANDIDATE_ID, release.get("source_record_id"));
        assertNull(release.get("status"));
        assertNull(release.get("country"));
        assertNull(release.get("medium_format"));
        assertNull(release.get("mb_release_id"));

        Map<String, Object> track = jdbcTemplate.queryForMap(
                "SELECT release_id, recording_id, disc_number, track_number, position, duration_ms "
                        + "FROM release_track");
        assertEquals(releaseId, track.get("release_id"));
        assertEquals(result.recordingId(), track.get("recording_id"));
        assertEquals(1, ((Number) track.get("disc_number")).intValue());
        assertEquals(1, ((Number) track.get("track_number")).intValue());
        assertEquals(0, ((Number) track.get("position")).intValue());
        assertEquals(269_000, ((Number) track.get("duration_ms")).intValue());

        // external_ref 的 V7 留痕列：来源记录为本地候选 ID，许可未知保持 NULL
        Map<String, Object> ref = jdbcTemplate.queryForMap(
                "SELECT source_provider, source_record_id, source_license, retrieved_at "
                        + "FROM external_ref WHERE id_type = 'MBID'");
        assertEquals("audd", ref.get("source_provider"));
        assertEquals(CANDIDATE_ID, ref.get("source_record_id"));
        assertNull(ref.get("source_license"));
        assertNotNull(ref.get("retrieved_at"));

        LibraryPage page = libraryService.page("user-1", 0, 20);
        assertEquals(1, page.items().size());
        assertEquals(result.recordingId(), page.items().get(0).row().recordingId());
        assertEquals(Map.of("MBID", "mb-1", "ISRC", "isrc-1"), page.items().get(0).externalIds());
        assertEquals("叶惠美", page.items().get(0).row().releaseTitle());
        assertEquals(LocalDate.parse("2003-07-31"), page.items().get(0).row().releaseDate());
        assertTrue(page.items().get(0).row().releaseLocalPlaceholder());
        assertNotNull(page.items().get(0).row().releaseTrackId());
        assertTrue(libraryService.detail("user-1", result.recordingId()).row().releaseLocalPlaceholder());

        // 同一 Recording 再多一条发行时，读取仍按 disc/track/id 取确定的第一条（占位发行是 disc 1）
        jdbcTemplate.update("INSERT INTO `release` (id, title, release_date, source_provider, "
                + "source_record_id, retrieved_at) VALUES ('release-2', '另一版发行', '2004-01-01', "
                + "'LOCAL', 'release-2', NOW(3))");
        jdbcTemplate.update("INSERT INTO release_track (id, release_id, recording_id, disc_number, "
                        + "track_number, position, duration_ms) VALUES ('track-2', 'release-2', ?, 2, 1, 0, 269000)",
                result.recordingId());
        LibraryPage again = libraryService.page("user-1", 0, 20);
        assertEquals(releaseId, again.items().get(0).row().releaseId());
    }

    @Test
    void candidateWithoutAlbumCreatesNoReleaseAndDetailAllowsNulls() {
        givenSucceededTask("audd", null, null);

        RecognitionConfirmResult result = confirmService.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, true));

        assertEquals(1, count("work"));
        assertEquals(1, count("recording"));
        assertEquals(0, count("`release`"));
        assertEquals(0, count("release_track"));

        LibraryEntry detail = libraryService.detail("user-1", result.recordingId());
        assertEquals(result.recordingId(), detail.row().recordingId());
        assertNull(detail.row().releaseTrackId());
        assertNull(detail.row().releaseId());
        assertEquals(List.of("周杰伦"), detail.row().artists());
        assertEquals(269_000, detail.row().durationMs().intValue());
    }

    @Test
    void confirmIsIdempotentInDatabase() {
        givenSucceededTask("audd", "叶惠美", LocalDate.parse("2003-07-31"));

        RecognitionConfirmResult first = confirmService.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, true));
        RecognitionConfirmResult second = confirmService.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, true));
        RecognitionConfirmResult third = confirmService.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, true));

        assertEquals(first.recordingId(), second.recordingId());
        assertEquals(first.recordingId(), third.recordingId());
        assertEquals(first.confirmedAt(), third.confirmedAt());
        assertEquals(1, count("work"));
        assertEquals(1, count("recording"));
        assertEquals(1, count("`release`"));
        assertEquals(1, count("release_track"));
        assertEquals(1, count("user_library"));
        assertEquals(1, eventCount("CONFIRMED"));
        assertEquals(1, eventCount("ADDED_TO_LIBRARY"));
    }

    @Test
    void detailReturnsFullStructureAndIsolatesUsers() {
        givenSucceededTask("audd", "叶惠美", LocalDate.parse("2003-07-31"));
        RecognitionConfirmResult result = confirmService.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, true));

        LibraryEntry detail = libraryService.detail("user-1", result.recordingId());
        assertEquals("晴天", detail.row().recordingTitle());
        assertEquals(List.of("周杰伦"), detail.row().artists());
        assertEquals(269_000, detail.row().durationMs().intValue());
        assertEquals(Map.of("MBID", "mb-1", "ISRC", "isrc-1"), detail.externalIds());
        assertEquals("叶惠美", detail.row().releaseTitle());
        assertNotNull(detail.row().releaseTrackId());

        // 跨用户与不存在的 Recording 同一语义：404
        assertThrows(ResourceNotFoundException.class,
                () -> libraryService.detail("user-2", result.recordingId()));
        assertThrows(ResourceNotFoundException.class,
                () -> libraryService.detail("user-1", MISSING_RECORDING_ID));
        assertThrows(InvalidRequestException.class,
                () -> libraryService.detail("user-1", "not-a-uuid"));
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
    void nonPlaceholderReleaseIsReportedAsFalse() {
        givenLibraryEntry("user-a", NON_PLACEHOLDER_RECORDING_ID, "work-a", "A 的歌");
        // 历史/正式发行：V7 默认值为 0，读取必须表现为 false，不能与占位发行混淆
        jdbcTemplate.update("INSERT INTO `release` (id, title, release_date, source_provider, "
                + "source_record_id, retrieved_at) VALUES ('rel-official', '正式发行', '2001-01-01', "
                + "'MUSICBRAINZ', 'rel-official', NOW(3))");
        jdbcTemplate.update("INSERT INTO release_track (id, release_id, recording_id, disc_number, "
                        + "track_number, position, duration_ms) VALUES ('track-official', 'rel-official', ?, "
                        + "1, 1, 0, 216000)", NON_PLACEHOLDER_RECORDING_ID);

        LibraryEntry entry = libraryService.page("user-a", 0, 20).items().get(0);

        assertEquals("rel-official", entry.row().releaseId());
        assertFalse(entry.row().releaseLocalPlaceholder());
        assertFalse(libraryService.detail("user-a", NON_PLACEHOLDER_RECORDING_ID)
                .row().releaseLocalPlaceholder());
    }

    @Test
    void emptyLibraryReturnsEmptyPage() {
        LibraryPage page = libraryService.page("user-empty", 0, 20);

        assertEquals(0, page.totalElements());
        assertEquals(0, page.totalPages());
        assertEquals(List.of(), page.items());
    }

    private void givenSucceededTask(String providerId, String album, LocalDate releaseHint) {
        // Provider 标识只用字符串代表“Mock / 非 Mock Provider 任务”，
        // 本测试不发起任何真实识别请求（测试替身，不是真实 Provider 验证）。
        recognitionRepository.insertTask(new RecognitionTaskRecord(TASK_ID, "user-1",
                RecognitionInputType.AUDIO_FINGERPRINT, null, null, "f".repeat(64), "dedupe", null,
                RecognitionTaskStatus.PENDING, null, 0, null, null, 0, 0, "trace",
                NOW, null, null, NOW.plusSeconds(86_400)));
        recognitionRepository.markRunning(TASK_ID, NOW);
        recognitionRepository.markTerminal(TASK_ID, RecognitionTaskStatus.SUCCEEDED,
                providerId, 1, null, null, 1, 0, NOW);
        recognitionRepository.insertCandidates(List.of(new RecognitionCandidateRecord(CANDIDATE_ID,
                TASK_ID, 0, "晴天", List.of("周杰伦"), album, 269_000, releaseHint,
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
