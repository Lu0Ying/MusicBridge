package com.musicbridge.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.library.JdbcLibraryRepository;
import com.musicbridge.library.LibraryPage;
import com.musicbridge.library.LibraryService;
import com.musicbridge.playlist.JdbcPlaylistRepository;
import com.musicbridge.playlist.PlaylistItemsPage;
import com.musicbridge.playlist.PlaylistRecord;
import com.musicbridge.playlist.PlaylistService;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.recognition.JdbcRecognitionHistoryRepository;
import com.musicbridge.recognition.JdbcRecognitionRepository;
import com.musicbridge.recognition.RecognitionCandidateRecord;
import com.musicbridge.recognition.RecognitionHistoryPage;
import com.musicbridge.recognition.RecognitionHistoryService;
import com.musicbridge.recognition.RecognitionTaskRecord;
import com.musicbridge.recognition.RecognitionTaskStatus;
import com.musicbridge.settings.JdbcSettingsRepository;
import com.musicbridge.settings.SettingsRepository;
import com.musicbridge.settings.UserSettingRecord;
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
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M3 真实 MySQL 往返测试：收藏持久化、历史幂等/确认关联/清理独立、歌单约束与级联、设置持久化。
 */
@EnabledIfEnvironmentVariable(named = "MB_RUN_MYSQL_IT", matches = "true")
class M3LibraryMySqlTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");
    private static final String USER = "user-m3";
    private static final String OTHER_USER = "user-other";
    private static final String WORK_ID = "work-m3";
    private static final String RECORDING_ID = "44444444-4444-4444-8444-444444444444";
    private static final String TASK_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";

    private static JdbcTemplate jdbcTemplate;
    private static ObjectMapper objectMapper;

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
        jdbcTemplate = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    }

    @BeforeEach
    void resetData() {
        for (String table : List.of("recognition_history", "recognition_candidate", "recognition_task",
                "playlist_item", "playlist", "user_setting", "app_setting", "user_library",
                "recording", "work")) {
            jdbcTemplate.update("DELETE FROM " + table);
        }
        jdbcTemplate.update("INSERT INTO work (id, title, is_local_placeholder, source_provider, retrieved_at) "
                + "VALUES (?, '晴天', 1, 'LOCAL', ?)", WORK_ID, java.sql.Timestamp.from(NOW));
        jdbcTemplate.update("INSERT INTO recording (id, work_id, title, artist_credits, duration_ms, version_type, "
                        + "source_provider, source_record_id, retrieved_at) VALUES (?, ?, '晴天', ?, 269000, "
                        + "'ORIGINAL', 'LOCAL', 'candidate-1', ?)",
                RECORDING_ID, WORK_ID, "[\"周杰伦\"]", java.sql.Timestamp.from(NOW));
        jdbcTemplate.update("INSERT INTO user_library (id, user_id, recording_id, added_at, source, favorite) "
                + "VALUES ('lib-m3', ?, ?, ?, 'RECOGNITION', 0)", USER, RECORDING_ID,
                java.sql.Timestamp.from(NOW));
    }

    @Test
    void favoritePersistsAndDoesNotCreateOrDeleteLibraryRows() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        LibraryService service = new LibraryService(new JdbcLibraryRepository(jdbcTemplate, objectMapper));

        assertTrue(service.updateFavorite(USER, RECORDING_ID, true));
        assertTrue(service.updateFavorite(USER, RECORDING_ID, true));
        assertEquals(1L, count("user_library"));
        LibraryPage favorites = new LibraryService(new JdbcLibraryRepository(jdbcTemplate, objectMapper))
                .favorites(USER, 0, 20);
        assertEquals(1, favorites.items().size());
        assertTrue(favorites.items().get(0).row().favorite());

        assertFalse(service.updateFavorite(USER, RECORDING_ID, false));
        assertEquals(1L, count("user_library"), "取消收藏不得删除曲库条目");
        assertEquals(0L, new LibraryService(new JdbcLibraryRepository(jdbcTemplate, objectMapper))
                .favorites(USER, 0, 20).totalElements());
        assertEquals(1L, new LibraryService(new JdbcLibraryRepository(jdbcTemplate, objectMapper))
                .page(USER, 0, 20).totalElements());
        assertEquals(0L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_library WHERE user_id = ?", Long.class, OTHER_USER));
        assertEquals(1L, count("user_library"));
    }

    @Test
    void playlistCrudPreventsDuplicatesAndKeepsSongsAfterDelete() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        JdbcPlaylistRepository repository = new JdbcPlaylistRepository(jdbcTemplate, objectMapper);
        PlaylistService service = new PlaylistService(repository,
                new JdbcLibraryRepository(jdbcTemplate, objectMapper), clock);

        PlaylistRecord playlist = service.create(USER, "通勤");
        assertEquals(0, playlist.itemCount());
        assertTrue(service.addItem(USER, playlist.id(), RECORDING_ID).added());
        assertFalse(service.addItem(USER, playlist.id(), RECORDING_ID).added(), "重复添加必须幂等");
        assertEquals(1L, count("playlist_item"));

        PlaylistItemsPage items = service.items(USER, playlist.id(), 0, 50);
        assertEquals(1, items.items().size());
        assertEquals("晴天", items.items().get(0).entry().row().recordingTitle());

        PlaylistRecord renamed = service.rename(USER, playlist.id(), "改名");
        assertEquals("改名", renamed.title());
        service.removeItem(USER, playlist.id(), RECORDING_ID);
        assertEquals(0L, count("playlist_item"));
        assertEquals(1L, count("user_library"));

        service.addItem(USER, playlist.id(), RECORDING_ID);
        assertEquals(1L, count("playlist_item"));
        service.delete(USER, playlist.id());
        assertEquals(0L, count("playlist"));
        assertEquals(0L, count("playlist_item"), "删除歌单仅级联删除关联");
        assertEquals(1L, count("recording"), "删除歌单不得删除歌曲数据");
        assertEquals(1L, count("user_library"), "删除歌单不得删除曲库条目");
    }

    @Test
    void historyIsIdempotentSurvivesTaskCleanupAndLinksRecording() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        RecognitionHistoryService historyService = new RecognitionHistoryService(
                new JdbcRecognitionHistoryRepository(jdbcTemplate, objectMapper), clock);
        JdbcRecognitionRepository recognitionRepository = new JdbcRecognitionRepository(jdbcTemplate, objectMapper);

        RecognitionTaskRecord task = new RecognitionTaskRecord(TASK_ID, USER, RecognitionInputType.RAW_AUDIO,
                "clip-1", "consent-1", null, "dedupe-1", null, RecognitionTaskStatus.PENDING, null,
                0, null, null, 0, 0, "trace-1", NOW.minusSeconds(5), null, null, NOW.plusSeconds(3600));
        recognitionRepository.insertTask(task);
        recognitionRepository.markRunning(TASK_ID, NOW.minusSeconds(4));
        recognitionRepository.markTerminal(TASK_ID, RecognitionTaskStatus.SUCCEEDED, "audd", 1,
                null, null, 0, 0, NOW);
        RecognitionCandidateRecord top = new RecognitionCandidateRecord("candidate-1", TASK_ID, 0,
                "晴天", List.of("周杰伦"), "叶惠美", 269_000, null, new BigDecimal("0.990"),
                Map.of(), null, NOW);

        historyService.recordTerminal(task, RecognitionTaskStatus.SUCCEEDED, "audd", null, top);
        historyService.recordTerminal(task, RecognitionTaskStatus.SUCCEEDED, "audd", null, top);
        assertEquals(1L, count("recognition_history"), "重复写入必须幂等");

        historyService.recordTerminal(task, RecognitionTaskStatus.SUCCEEDED, "mock-recognition", null, top);
        assertEquals(1L, count("recognition_history"), "Mock 结果不得写入历史");

        historyService.linkRecording(USER, TASK_ID, RECORDING_ID);
        RecognitionHistoryPage page = historyService.page(USER, 0, 20, null);
        assertEquals(1, page.items().size());
        assertEquals("晴天", page.items().get(0).title());
        assertEquals(RECORDING_ID, page.items().get(0).recordingId());
        assertEquals(0L, historyService.page(OTHER_USER, 0, 20, null).totalElements());

        historyService.recordTerminal(task, RecognitionTaskStatus.NO_MATCH, "audd", null, null);
        assertEquals(1L, count("recognition_history"), "同一 recognitionId 不产生多行");

        recognitionRepository.deleteExpired(NOW.plusSeconds(7200), 100);
        assertEquals(0L, count("recognition_task"));
        assertEquals(1L, count("recognition_history"), "历史不得随任务 24h 清理删除");
    }

    @Test
    void settingsPersistAcrossRepositoryInstances() {
        SettingsRepository first = new JdbcSettingsRepository(jdbcTemplate);
        assertTrue(first.findUserSetting(USER).isEmpty());

        first.upsertUserSetting(USER, "zh-TW", false);
        first.upsertAppSetting("provider_overrides", "{\"audd\":{\"enabled\":true,\"priority\":80}}");

        SettingsRepository second = new JdbcSettingsRepository(jdbcTemplate);
        Optional<UserSettingRecord> lyrics = second.findUserSetting(USER);
        assertTrue(lyrics.isPresent());
        assertEquals("zh-TW", lyrics.get().lyricsLanguage());
        assertFalse(lyrics.get().lyricsPreferSynced());
        String storedOverrides = second.findAppSetting("provider_overrides").orElseThrow();
        assertTrue(storedOverrides.contains("audd"));
        assertTrue(storedOverrides.contains("80"));
        assertTrue(storedOverrides.contains("true"));
        assertNull(second.findUserSetting(OTHER_USER).orElse(null));

        second.upsertUserSetting(USER, "en", true);
        assertEquals("en", first.findUserSetting(USER).orElseThrow().lyricsLanguage());
    }

    private static long count(String table) {
        Long value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return value == null ? 0 : value;
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("需要环境变量 " + name);
        }
        return value;
    }
}
