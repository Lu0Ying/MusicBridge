package com.musicbridge.integration;

import com.musicbridge.download.DownloadTaskRecord;
import com.musicbridge.download.DownloadTaskStatus;
import com.musicbridge.download.JdbcDownloadTaskRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M6 下载任务真实 MySQL 往返：V10 迁移、活跃任务唯一约束、状态/进度转换与用户隔离。
 */
@EnabledIfEnvironmentVariable(named = "MB_RUN_MYSQL_IT", matches = "true")
class M6DownloadTaskMySqlTest {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");
    private static final String RECORDING_ID = "66666666-6666-4666-8666-666666666666";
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
        jdbcTemplate.update("DELETE FROM download_task");
        jdbcTemplate.update("DELETE FROM user_library");
        jdbcTemplate.update("DELETE FROM recording");
        jdbcTemplate.update("DELETE FROM work");
        jdbcTemplate.update("INSERT INTO work (id, title, is_local_placeholder, source_provider, retrieved_at) "
                + "VALUES ('work-m6', '晴天', 1, 'LOCAL', ?)", java.sql.Timestamp.from(NOW));
        jdbcTemplate.update("INSERT INTO recording (id, work_id, title, artist_credits, duration_ms, version_type, "
                        + "source_provider, source_record_id, retrieved_at) VALUES (?, 'work-m6', '晴天', ?, 269000, "
                        + "'ORIGINAL', 'LOCAL', 'candidate-m6', ?)",
                RECORDING_ID, "[\"周杰伦\"]", java.sql.Timestamp.from(NOW));
    }

    @Test
    void taskLifecyclePersistsAndActiveUniqueConstraintPreventsDuplicates() {
        JdbcDownloadTaskRepository repository = new JdbcDownloadTaskRepository(jdbcTemplate);
        String taskId = UUID.randomUUID().toString();
        DownloadTaskRecord task = task(taskId, "user-m6");

        repository.insert(task);
        assertEquals(1L, repository.count("user-m6"));
        assertTrue(repository.findActive("user-m6", RECORDING_ID, "archiveorg", "item-1/song.mp3").isPresent());
        assertFalse(repository.findActive("other-user", RECORDING_ID, "archiveorg", "item-1/song.mp3").isPresent());
        assertThrows(DuplicateKeyException.class,
                () -> repository.insert(task(UUID.randomUUID().toString(), "user-m6")));

        assertTrue(repository.markRunning(taskId, "user-m6", NOW.plusSeconds(1)));
        assertFalse(repository.markRunning(taskId, "user-m6", NOW.plusSeconds(2)));
        assertEquals(1, repository.updateProgress(taskId, 1024L, 2048L));
        DownloadTaskRecord running = repository.findByIdAndUserId(taskId, "user-m6").orElseThrow();
        assertEquals(DownloadTaskStatus.RUNNING, running.status());
        assertEquals(1024L, running.bytesDownloaded());
        assertEquals(2048L, running.totalBytes());
        assertTrue(repository.findByIdAndUserId(taskId, "other-user").isEmpty());

        assertTrue(repository.markCompleted(taskId, 2048L, 2048L, NOW.plusSeconds(3)));
        DownloadTaskRecord completed = repository.findByIdAndUserId(taskId, "user-m6").orElseThrow();
        assertEquals(DownloadTaskStatus.COMPLETED, completed.status());
        assertEquals(2048L, completed.bytesDownloaded());
        assertNotNull(completed.finishedAt());
        assertFalse(repository.findActive("user-m6", RECORDING_ID, "archiveorg", "item-1/song.mp3").isPresent());

        // 完成后 active_key 为 NULL，可重新创建同一来源的新任务
        String secondId = UUID.randomUUID().toString();
        repository.insert(task(secondId, "user-m6"));
        assertEquals(2L, repository.count("user-m6"));
        assertTrue(repository.markCancelled(secondId, NOW.plusSeconds(4)));
        assertFalse(repository.markFailed(secondId, "X", "x", NOW.plusSeconds(5)));
        assertEquals(DownloadTaskStatus.CANCELLED,
                repository.findByIdAndUserId(secondId, "user-m6").orElseThrow().status());
        assertEquals(2, repository.findPage("user-m6", 0, 20).size());
        assertEquals(0, repository.findPage("other-user", 0, 20).size());
    }

    private static DownloadTaskRecord task(String id, String userId) {
        return new DownloadTaskRecord(id, userId, RECORDING_ID, "archiveorg",
                "source-token", "item-1/song.mp3", "song.mp3", "MP3", "audio/mpeg", 2048L,
                0L, 2048L, "CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/",
                "https://archive.org/details/item-1", DownloadTaskStatus.READY,
                null, null, NOW, null, null);
    }

    private static void assertNotNull(Object value) {
        assertTrue(value != null);
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("需要环境变量 " + name);
        }
        return value;
    }
}
