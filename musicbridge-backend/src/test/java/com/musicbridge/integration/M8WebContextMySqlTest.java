package com.musicbridge.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.library.JdbcLibraryRepository;
import com.musicbridge.library.LibraryService;
import com.musicbridge.security.ExtensionPairingService;
import com.musicbridge.security.SecurityProperties;
import com.musicbridge.settings.SettingsRepository;
import com.musicbridge.webcontext.JdbcWebContextRepository;
import com.musicbridge.webcontext.WebContextService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M8 网页上下文 MySQL 8.4 往返测试：V12 迁移、幂等提交、关联曲库、收藏联动与跨用户隔离。
 */
@EnabledIfEnvironmentVariable(named = "MB_RUN_MYSQL_IT", matches = "true")
class M8WebContextMySqlTest {

    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");
    private static final String USER = "local-user";
    private static final String OTHER = "other-user";
    private static final String WORK_ID = "work-m8";
    private static final String RECORDING_ID = "44444444-4444-4444-8444-444444444444";
    private static final String CLIENT_CONTEXT_ID = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";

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
        for (String table : List.of("web_context", "user_library", "recording", "work", "app_setting")) {
            jdbcTemplate.update("DELETE FROM " + table);
        }
        jdbcTemplate.update("INSERT INTO work (id, title, is_local_placeholder, source_provider, retrieved_at) "
                + "VALUES (?, '晴天', 1, 'LOCAL', ?)", WORK_ID, java.sql.Timestamp.from(NOW));
        jdbcTemplate.update("INSERT INTO recording (id, work_id, title, artist_credits, duration_ms, version_type, "
                        + "source_provider, source_record_id, retrieved_at) VALUES (?, ?, '晴天', ?, 269000, "
                        + "'ORIGINAL', 'LOCAL', 'candidate-m8', ?)",
                RECORDING_ID, WORK_ID, "[\"周杰伦\"]", java.sql.Timestamp.from(NOW));
        jdbcTemplate.update("INSERT INTO user_library (id, user_id, recording_id, added_at, source, favorite) "
                + "VALUES ('lib-m8', ?, ?, ?, 'RECOGNITION', 0)", USER, RECORDING_ID,
                java.sql.Timestamp.from(NOW));
    }

    @Test
    void contextPersistsDeduplicatesLinksAndFavoritesWithoutTouchingRecordings() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        JdbcWebContextRepository repository = new JdbcWebContextRepository(jdbcTemplate);
        LibraryService libraryService = new LibraryService(new JdbcLibraryRepository(jdbcTemplate, objectMapper));
        WebContextService service = new WebContextService(repository,
                new JdbcLibraryRepository(jdbcTemplate, objectMapper), clock);

        WebContextService.CreateCommand command = new WebContextService.CreateCommand(
                CLIENT_CONTEXT_ID, "视频页面", "https://example.com/watch?v=1", "视频标题", 3300,
                NOW.minusSeconds(5));
        WebContextService.CreateResult first = service.create(USER, command);
        assertFalse(first.deduplicated());
        WebContextService.CreateResult duplicate = service.create(USER, command);
        assertTrue(duplicate.deduplicated());
        assertEquals(first.record().id(), duplicate.record().id());
        assertEquals(1L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM web_context", Long.class));
        // 网页标题不会写入歌曲元数据
        assertEquals("晴天", jdbcTemplate.queryForObject(
                "SELECT title FROM recording WHERE id = ?", String.class, RECORDING_ID));
        assertEquals(1L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM recording", Long.class));

        String contextId = first.record().id();
        WebContextService.WebContextView linked = service.linkRecording(USER, contextId, RECORDING_ID);
        assertEquals(RECORDING_ID, linked.recordingId());
        assertEquals("晴天", linked.recordingTitle());
        // 重复关联幂等
        assertEquals(RECORDING_ID, service.linkRecording(USER, contextId, RECORDING_ID).recordingId());
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM web_context WHERE recording_id = ?", Long.class, RECORDING_ID));

        libraryService.updateFavorite(USER, RECORDING_ID, true);
        assertEquals(1, service.page(USER, 0, 20, RECORDING_ID).totalElements());
        assertTrue(service.get(USER, contextId).favorite());
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_library WHERE user_id = ? AND favorite = 1", Long.class, USER));

        // 跨用户隔离
        assertEquals(0, service.page(OTHER, 0, 20, null).totalElements());
        assertEquals(0L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM web_context WHERE user_id = ?", Long.class, OTHER));

        WebContextService.WebContextView unlinked = service.unlinkRecording(USER, contextId);
        assertNull(unlinked.recordingId());
        assertEquals(1L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM web_context", Long.class));
        assertEquals(1L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_library", Long.class));
    }

    @Test
    void extensionPairingTokenPersistsInAppSettingOnly() {
        SettingsRepository settingsRepository = new com.musicbridge.settings.JdbcSettingsRepository(jdbcTemplate);
        SecurityProperties properties = new SecurityProperties();
        properties.setLocalUserId(USER);
        ExtensionPairingService service = new ExtensionPairingService(settingsRepository, properties, objectMapper);
        String token = service.getOrCreateToken();
        String storedJson = jdbcTemplate.queryForObject(
                "SELECT CAST(setting_value AS CHAR) FROM app_setting WHERE setting_key = ?",
                String.class, "extension_pairing_token");
        assertTrue(storedJson.contains(token));
        assertTrue(service.verify(token));
        assertFalse(service.verify("wrong"));
        assertTrue(service.isConfigured());
        String regenerated = service.regenerateToken();
        assertFalse(service.verify(token));
        assertTrue(service.verify(regenerated));
        // 无其他 app_setting 键被意外写入
        assertEquals(1L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM app_setting", Long.class));
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("缺少环境变量: " + name);
        }
        return value;
    }
}
