package com.musicbridge.integration;

import com.musicbridge.lyricsdraft.JdbcLyricsDraftRepository;
import com.musicbridge.lyricsdraft.LyricsDraftRecord;
import com.musicbridge.settings.JdbcSettingsRepository;
import com.musicbridge.settings.UserSettingRecord;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M7 真实 MySQL 8.4 往返：V11 迁移、AI 草稿独立存储/编辑/删除/用户隔离、设置开关持久化与歌词表隔离。
 */
@EnabledIfEnvironmentVariable(named = "MB_RUN_MYSQL_IT", matches = "true")
class M7LyricsDraftMySqlTest {

    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");
    private static final String USER = "user-m7";
    private static final String OTHER = "user-other";
    private static final String RECORDING_ID = "77777777-7777-4777-8777-777777777777";
    private static JdbcTemplate jdbcTemplate;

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
    }

    @BeforeEach
    void resetData() {
        for (String table : java.util.List.of("lyrics_draft", "lyric_line", "lyrics", "user_setting",
                "app_setting", "user_library", "recognition_history", "playlist_item", "playlist",
                "download_task", "recording", "work")) {
            jdbcTemplate.update("DELETE FROM " + table);
        }
        jdbcTemplate.update("INSERT INTO work (id, title, is_local_placeholder, source_provider, retrieved_at) "
                + "VALUES ('work-m7', '晴天', 1, 'LOCAL', ?)", java.sql.Timestamp.from(NOW));
        jdbcTemplate.update("INSERT INTO recording (id, work_id, title, artist_credits, duration_ms, version_type, "
                        + "source_provider, source_record_id, retrieved_at) VALUES (?, 'work-m7', '晴天', ?, 269000, "
                        + "'ORIGINAL', 'LOCAL', 'candidate-m7', ?)",
                RECORDING_ID, "[\"周杰伦\"]", java.sql.Timestamp.from(NOW));
        jdbcTemplate.update("INSERT INTO user_library (id, user_id, recording_id, added_at, source, favorite) "
                + "VALUES ('lib-m7', ?, ?, ?, 'RECOGNITION', 0)", USER, RECORDING_ID,
                java.sql.Timestamp.from(NOW));
    }

    @Test
    void draftLifecyclePersistsIsUserIsolatedAndDoesNotTouchLyricsTables() {
        JdbcLyricsDraftRepository repository = new JdbcLyricsDraftRepository(jdbcTemplate);
        String draftId = UUID.randomUUID().toString();
        LyricsDraftRecord draft = new LyricsDraftRecord(draftId, USER, RECORDING_ID, "AI_DRAFT",
                "DRAFT", "原创歌词\n第二行", "zh-CN", "openai-compatible", "model-1",
                "雨夜归途", "安静", "民谣", "主歌/副歌", NOW, NOW);
        repository.insert(draft);

        LyricsDraftRecord loaded = new JdbcLyricsDraftRepository(jdbcTemplate)
                .findByIdAndUserId(draftId, USER).orElseThrow();
        assertEquals("AI_DRAFT", loaded.draftType());
        assertEquals("DRAFT", loaded.status());
        assertEquals("原创歌词\n第二行", loaded.content());
        assertEquals("雨夜归途", loaded.theme());
        assertTrue(repository.findByIdAndUserId(draftId, OTHER).isEmpty());
        assertEquals(1, repository.count(USER, RECORDING_ID));
        assertEquals(1, repository.count(USER, null));
        assertEquals(0, repository.count(OTHER, null));
        assertEquals(1, repository.findPage(USER, RECORDING_ID, 0, 20).size());
        assertEquals(0, repository.findPage(OTHER, null, 0, 20).size());

        assertTrue(repository.updateContent(draftId, USER, "修改后的草稿", NOW.plusSeconds(1)));
        assertFalse(repository.updateContent(draftId, OTHER, "越权", NOW.plusSeconds(2)));
        LyricsDraftRecord edited = repository.findByIdAndUserId(draftId, USER).orElseThrow();
        assertEquals("EDITED", edited.status());
        assertEquals("修改后的草稿", edited.content());

        assertEquals(0L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM lyrics", Long.class));
        assertEquals(0L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM lyric_line", Long.class));
        assertEquals(1L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM recording", Long.class));
        assertEquals(1L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_library", Long.class));

        assertFalse(repository.deleteByIdAndUserId(draftId, OTHER));
        assertTrue(repository.deleteByIdAndUserId(draftId, USER));
        assertEquals(0, repository.count(USER, null));
        assertEquals(1L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM recording", Long.class),
                "删除草稿不得删除曲库歌曲");
        assertEquals(1L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_library", Long.class),
                "删除草稿不得删除收藏/曲库条目");
    }

    @Test
    void aiLyricsSwitchPersistsPerUserAndDefaultsClosed() {
        JdbcSettingsRepository repository = new JdbcSettingsRepository(jdbcTemplate);
        repository.upsertUserSetting(USER, "zh-CN", true, "argos", "zh-CN", false);
        UserSettingRecord disabled = new JdbcSettingsRepository(jdbcTemplate)
                .findUserSetting(USER).orElseThrow();
        assertFalse(disabled.aiLyricsEnabled());

        repository.upsertUserSetting(USER, "zh-CN", true, "argos", "zh-CN", true);
        UserSettingRecord enabled = new JdbcSettingsRepository(jdbcTemplate)
                .findUserSetting(USER).orElseThrow();
        assertTrue(enabled.aiLyricsEnabled());
        assertEquals(Optional.empty(), new JdbcSettingsRepository(jdbcTemplate).findUserSetting(OTHER));

        // 旧 5 参数更新不得覆盖 AI 开关
        repository.upsertUserSetting(USER, "zh-TW", false, "deepl", "ja-JP");
        UserSettingRecord updated = new JdbcSettingsRepository(jdbcTemplate)
                .findUserSetting(USER).orElseThrow();
        assertEquals("zh-TW", updated.lyricsLanguage());
        assertTrue(updated.aiLyricsEnabled(), "更新歌词/翻译偏好不得重置 AI 开关");
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("需要环境变量 " + name);
        }
        return value;
    }
}
