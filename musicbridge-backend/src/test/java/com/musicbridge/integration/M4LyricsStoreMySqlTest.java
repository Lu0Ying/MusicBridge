package com.musicbridge.integration;

import com.musicbridge.lyrics.LyricsConsistencyService;
import com.musicbridge.lyrics.LyricsStore;
import com.musicbridge.lyrics.StoredLyrics;
import com.musicbridge.provider.lyrics.LyricLineDTO;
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
 * 歌词持久化真实 MySQL 往返：复用 lyrics / lyric_line 表、重启读取、幂等与 Mock 隔离。
 */
@EnabledIfEnvironmentVariable(named = "MB_RUN_MYSQL_IT", matches = "true")
class M4LyricsStoreMySqlTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");
    private static final String RECORDING_ID = "rec-m4";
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
        jdbcTemplate.update("DELETE FROM recording");
        jdbcTemplate.update("DELETE FROM work");
        jdbcTemplate.update("INSERT INTO work (id, title, is_local_placeholder, source_provider, retrieved_at) "
                + "VALUES ('work-m4', '晴天', 1, 'LOCAL', ?)", java.sql.Timestamp.from(NOW));
        jdbcTemplate.update("INSERT INTO recording (id, work_id, title, artist_credits, duration_ms, version_type, "
                        + "source_provider, source_record_id, retrieved_at) VALUES (?, 'work-m4', '晴天', ?, 269000, "
                        + "'ORIGINAL', 'LOCAL', 'candidate-m4', ?)",
                RECORDING_ID, "[\"周杰伦\"]", java.sql.Timestamp.from(NOW));
    }

    @Test
    void savesAndReadsLyricsAcrossStoreInstances() {
        LyricsStore store = newStore();
        Optional<StoredLyrics> saved = store.save(RECORDING_ID, "zh-CN", "lrclib", "普通歌词", List.of(
                new LyricLineDTO(1, 0, null, "第一行"),
                new LyricLineDTO(2, 3000, null, "第二行")));

        assertTrue(saved.isPresent());
        StoredLyrics value = saved.get();
        assertEquals("lrclib", value.providerId());
        assertEquals("普通歌词", value.plainText());
        assertEquals(2, value.lines().size());
        assertEquals("第二行", value.lines().get(1).text());

        LyricsStore restarted = newStore();
        Optional<StoredLyrics> loaded = restarted.find(RECORDING_ID);
        assertTrue(loaded.isPresent());
        assertEquals(value.lyricsId(), loaded.get().lyricsId());
        assertEquals(2, loaded.get().lines().size());
        assertEquals(3000, loaded.get().lines().get(1).startMs());
        assertEquals(1L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM lyrics", Long.class));
        assertEquals(2L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM lyric_line", Long.class));
    }

    @Test
    void duplicateSaveIsIdempotentAndMockIsNeverStored() {
        LyricsStore store = newStore();
        store.save(RECORDING_ID, "zh-CN", "lrclib", "第一版", List.of());
        store.save(RECORDING_ID, "zh-CN", "lrclib", "重复写入", List.of());

        assertEquals(1L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM lyrics", Long.class));
        assertEquals("第一版", store.find(RECORDING_ID).orElseThrow().plainText());

        assertTrue(store.save(RECORDING_ID, "zh-CN", "mock-lyrics", "示例", List.of()).isEmpty());
        assertEquals("lrclib", store.find(RECORDING_ID).orElseThrow().providerId());
        assertFalse(store.find(RECORDING_ID).orElseThrow().plainText().contains("示例"));
    }

    @Test
    void plainOnlyLyricsRoundTripsWithoutLines() {
        LyricsStore store = newStore();
        store.save(RECORDING_ID, "zh-CN", "lrclib", "只有普通歌词", List.of());

        StoredLyrics loaded = store.find(RECORDING_ID).orElseThrow();
        assertEquals("只有普通歌词", loaded.plainText());
        assertTrue(loaded.lines().isEmpty());
    }

    private static LyricsStore newStore() {
        return new LyricsStore(jdbcTemplate,
                new LyricsConsistencyService(jdbcTemplate, new DataSourceTransactionManager(dataSource)));
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("需要环境变量 " + name);
        }
        return value;
    }
}
