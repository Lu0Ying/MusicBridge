package com.musicbridge.integration;

import com.musicbridge.lyrics.LyricsConsistencyService;
import com.musicbridge.lyrics.LyricsStore;
import com.musicbridge.lyrics.StoredLyrics;
import com.musicbridge.provider.lyrics.LyricLineDTO;
import com.musicbridge.settings.JdbcSettingsRepository;
import com.musicbridge.settings.UserSettingRecord;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M5 翻译/音译变体真实 MySQL 往返：原文保留、独立保存、逐行时间戳关联、多语言/多 Provider 隔离与设置持久化。
 */
@EnabledIfEnvironmentVariable(named = "MB_RUN_MYSQL_IT", matches = "true")
class M5LyricsVariantMySqlTest {

    private static final Instant NOW = Instant.parse("2026-12-24T00:00:00Z");
    private static final String RECORDING_ID = "55555555-5555-4555-8555-555555555555";
    private static JdbcTemplate jdbcTemplate;
    private static DriverManagerDataSource dataSource;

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
        dataSource = new DriverManagerDataSource(url, user, password);
        jdbcTemplate = new JdbcTemplate(dataSource);
    }

    @BeforeEach
    void resetData() {
        jdbcTemplate.update("DELETE FROM lyric_line");
        jdbcTemplate.update("DELETE FROM lyrics");
        jdbcTemplate.update("DELETE FROM user_setting");
        jdbcTemplate.update("DELETE FROM recording");
        jdbcTemplate.update("DELETE FROM work");
        jdbcTemplate.update("INSERT INTO work (id, title, is_local_placeholder, source_provider, retrieved_at) "
                + "VALUES ('work-m5', '晴天', 1, 'LOCAL', ?)", java.sql.Timestamp.from(NOW));
        jdbcTemplate.update("INSERT INTO recording (id, work_id, title, artist_credits, duration_ms, version_type, "
                        + "source_provider, source_record_id, retrieved_at) VALUES (?, 'work-m5', '晴天', ?, 269000, "
                        + "'ORIGINAL', 'LOCAL', 'candidate-m5', ?)",
                RECORDING_ID, "[\"周杰伦\"]", java.sql.Timestamp.from(NOW));
    }

    @Test
    void variantsAreStoredIndependentlyAndPreserveOriginalAndTimestamps() {
        LyricsStore store = newStore();
        StoredLyrics original = store.save(RECORDING_ID, "zh-CN", "lrclib", "你好\n世界", List.of(
                new LyricLineDTO(1, 0, null, "你好"),
                new LyricLineDTO(2, 3000, null, "世界"))).orElseThrow();
        String originalId = original.lyricsId();

        StoredLyrics translation = store.saveVariant(RECORDING_ID, originalId, "TRANSLATION", "en",
                "argos", "Hello\nWorld", List.of(
                        new LyricLineDTO(1, 0, null, "Hello"),
                        new LyricLineDTO(2, 3000, null, "World"))).orElseThrow();
        StoredLyrics transliteration = store.saveVariant(RECORDING_ID, originalId, "TRANSLITERATION",
                "zh-CN", "icu4j", "ni hao\nshi jie", List.of(
                        new LyricLineDTO(1, 0, null, "ni hao"),
                        new LyricLineDTO(2, 3000, null, "shi jie"))).orElseThrow();
        StoredLyrics japaneseTranslation = store.saveVariant(RECORDING_ID, originalId, "TRANSLATION",
                "ja", "argos", "こんにちは\n世界", List.of(
                        new LyricLineDTO(1, 0, null, "こんにちは"),
                        new LyricLineDTO(2, 3000, null, "世界"))).orElseThrow();

        assertTrue(translation.lyricsId() != null && !translation.lyricsId().equals(originalId));
        assertEquals(originalId, translation.sourceLyricsId());
        assertEquals("TRANSLATION", rowKind(translation.lyricsId()));
        assertEquals("TRANSLITERATION", rowKind(transliteration.lyricsId()));
        assertEquals("TRANSLATION", rowKind(japaneseTranslation.lyricsId()));
        assertEquals(4L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM lyrics", Long.class));
        assertEquals(8L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM lyric_line", Long.class));

        StoredLyrics restarted = newStore().find(RECORDING_ID).orElseThrow();
        assertEquals(originalId, restarted.lyricsId());
        assertEquals("你好\n世界", restarted.plainText());
        assertEquals(2, restarted.lines().size());
        assertEquals(0, restarted.lines().get(0).startMs());
        assertEquals(3000, restarted.lines().get(1).startMs());

        StoredLyrics loadedTranslation = newStore()
                .findVariant(RECORDING_ID, "TRANSLATION", "en", "argos").orElseThrow();
        assertEquals("Hello", loadedTranslation.lines().get(0).text());
        assertEquals(0, loadedTranslation.lines().get(0).startMs());
        assertEquals(3000, loadedTranslation.lines().get(1).startMs());
        assertEquals(1, loadedTranslation.lines().get(0).lineNo());
        assertEquals(originalId, loadedTranslation.sourceLyricsId());

        StoredLyrics loadedTransliteration = newStore()
                .findVariant(RECORDING_ID, "TRANSLITERATION", "zh-CN", "icu4j").orElseThrow();
        assertEquals("ni hao", loadedTransliteration.lines().get(0).text());
        assertFalse(newStore().findVariant(RECORDING_ID, "TRANSLATION", "fr", "argos").isPresent());
    }

    @Test
    void duplicateSaveIsIdempotentAndMockIsRejected() {
        LyricsStore store = newStore();
        StoredLyrics original = store.save(RECORDING_ID, "zh-CN", "lrclib", "你好", List.of(
                new LyricLineDTO(1, 0, null, "你好"))).orElseThrow();
        store.saveVariant(RECORDING_ID, original.lyricsId(), "TRANSLATION", "en", "argos",
                "Hello", List.of(new LyricLineDTO(1, 0, null, "Hello")));
        store.saveVariant(RECORDING_ID, original.lyricsId(), "TRANSLATION", "en", "argos",
                "Changed", List.of(new LyricLineDTO(1, 0, null, "Changed")));

        assertEquals(2L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM lyrics", Long.class));
        assertEquals("Hello", store.findVariant(RECORDING_ID, "TRANSLATION", "en", "argos")
                .orElseThrow().plainText());
        assertTrue(store.saveVariant(RECORDING_ID, original.lyricsId(), "TRANSLATION", "en",
                "mock-translation", "示例", List.of(new LyricLineDTO(1, 0, null, "示例"))).isEmpty());
        assertFalse(store.findVariant(RECORDING_ID, "TRANSLATION", "en", "mock-translation").isPresent());
        assertEquals("你好", store.find(RECORDING_ID).orElseThrow().plainText());
    }

    @Test
    void staleSourceLyricsReplacesOnlySameVariantKey() {
        LyricsStore store = newStore();
        StoredLyrics original = store.save(RECORDING_ID, "zh-CN", "lrclib", "你好", List.of(
                new LyricLineDTO(1, 0, null, "你好"))).orElseThrow();
        store.saveVariant(RECORDING_ID, original.lyricsId(), "TRANSLATION", "en", "argos",
                "Hello", List.of(new LyricLineDTO(1, 0, null, "Hello")));
        store.saveVariant(RECORDING_ID, original.lyricsId(), "TRANSLATION", "ja", "argos",
                "こんにちは", List.of(new LyricLineDTO(1, 0, null, "こんにちは")));

        store.saveVariant(RECORDING_ID, "another-original-id", "TRANSLATION", "en", "argos",
                "Hi", List.of(new LyricLineDTO(1, 0, null, "Hi")));

        assertEquals("Hi", store.findVariant(RECORDING_ID, "TRANSLATION", "en", "argos")
                .orElseThrow().plainText());
        assertEquals("こんにちは", store.findVariant(RECORDING_ID, "TRANSLATION", "ja", "argos")
                .orElseThrow().plainText());
        assertEquals("你好", store.find(RECORDING_ID).orElseThrow().plainText());
        assertEquals(3L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM lyrics", Long.class));
    }

    @Test
    void translationSettingsPersistAcrossRepositoryInstances() {
        JdbcSettingsRepository repository = new JdbcSettingsRepository(jdbcTemplate);
        repository.upsertUserSetting("user-1", "zh-TW", false, "deepl", "ja-JP");

        UserSettingRecord loaded = new JdbcSettingsRepository(jdbcTemplate)
                .findUserSetting("user-1").orElseThrow();
        assertEquals("zh-TW", loaded.lyricsLanguage());
        assertFalse(loaded.lyricsPreferSynced());
        assertEquals("deepl", loaded.translationProvider());
        assertEquals("ja-JP", loaded.translationLanguage());

        repository.upsertAppSetting("deepl_api_key", "\"secret-not-returned\"");
        assertEquals(Optional.of("\"secret-not-returned\""),
                new JdbcSettingsRepository(jdbcTemplate).findAppSetting("deepl_api_key"));
    }

    private static LyricsStore newStore() {
        return new LyricsStore(jdbcTemplate,
                new LyricsConsistencyService(jdbcTemplate, new DataSourceTransactionManager(dataSource)));
    }

    private static String rowKind(String lyricsId) {
        return jdbcTemplate.queryForObject("SELECT kind FROM lyrics WHERE id = ?", String.class, lyricsId);
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("需要环境变量 " + name);
        }
        return value;
    }
}
