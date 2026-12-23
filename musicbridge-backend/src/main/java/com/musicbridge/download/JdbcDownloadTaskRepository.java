package com.musicbridge.download;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 下载任务 JDBC 仓储。
 */
@Repository
public class JdbcDownloadTaskRepository implements DownloadTaskRepository {

    private static final String COLUMNS = "id, user_id, recording_id, provider_id, source_id, source_key, "
            + "file_name, format, mime_type, expected_size_bytes, bytes_downloaded, total_bytes, "
            + "license, license_url, page_url, status, error_code, error_message, "
            + "created_at, started_at, finished_at ";

    private final JdbcTemplate jdbcTemplate;

    public JdbcDownloadTaskRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void insert(DownloadTaskRecord task) {
        String activeKey = task.status().terminal() ? null : activeKey(task);
        jdbcTemplate.update("INSERT INTO download_task (id, user_id, recording_id, provider_id, source_id, "
                        + "source_key, file_name, format, mime_type, expected_size_bytes, bytes_downloaded, "
                        + "total_bytes, license, license_url, page_url, status, error_code, error_message, "
                        + "created_at, started_at, finished_at, active_key) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                task.id(), task.userId(), task.recordingId(), task.providerId(), task.sourceId(),
                task.sourceKey(), task.fileName(), task.format(), task.mimeType(), task.expectedSizeBytes(),
                task.bytesDownloaded(), task.totalBytes(), task.license(), task.licenseUrl(), task.pageUrl(),
                task.status().name(), task.errorCode(), task.errorMessage(),
                timestamp(task.createdAt()), timestamp(task.startedAt()), timestamp(task.finishedAt()), activeKey);
    }

    @Override
    public Optional<DownloadTaskRecord> findByIdAndUserId(String taskId, String userId) {
        return jdbcTemplate.query("SELECT " + COLUMNS + "FROM download_task WHERE id = ? AND user_id = ?",
                ROW_MAPPER, taskId, userId).stream().findFirst();
    }

    @Override
    public Optional<DownloadTaskRecord> findActive(String userId, String recordingId,
                                                   String providerId, String sourceKey) {
        return jdbcTemplate.query("SELECT " + COLUMNS + "FROM download_task "
                        + "WHERE user_id = ? AND recording_id = ? AND provider_id = ? AND source_key = ? "
                        + "AND status IN ('READY', 'RUNNING') ORDER BY created_at DESC LIMIT 1",
                ROW_MAPPER, userId, recordingId, providerId, sourceKey).stream().findFirst();
    }

    @Override
    public List<DownloadTaskRecord> findPage(String userId, int offset, int limit) {
        return jdbcTemplate.query("SELECT " + COLUMNS + "FROM download_task WHERE user_id = ? "
                + "ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?", ROW_MAPPER, userId, limit, offset);
    }

    @Override
    public long count(String userId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM download_task WHERE user_id = ?", Long.class, userId);
        return count == null ? 0 : count;
    }

    @Override
    public boolean markRunning(String taskId, String userId, Instant startedAt) {
        return jdbcTemplate.update("UPDATE download_task SET status = 'RUNNING', started_at = ? "
                        + "WHERE id = ? AND user_id = ? AND status = 'READY'",
                timestamp(startedAt), taskId, userId) > 0;
    }

    @Override
    public int updateProgress(String taskId, long bytesDownloaded, Long totalBytes) {
        return jdbcTemplate.update("UPDATE download_task SET bytes_downloaded = ?, "
                        + "total_bytes = COALESCE(?, total_bytes) WHERE id = ? AND status = 'RUNNING'",
                bytesDownloaded, totalBytes, taskId);
    }

    @Override
    public boolean markCompleted(String taskId, long bytesDownloaded, Long totalBytes, Instant finishedAt) {
        return jdbcTemplate.update("UPDATE download_task SET status = 'COMPLETED', bytes_downloaded = ?, "
                        + "total_bytes = COALESCE(?, total_bytes), finished_at = ?, active_key = NULL "
                        + "WHERE id = ? AND status = 'RUNNING'",
                bytesDownloaded, totalBytes, timestamp(finishedAt), taskId) > 0;
    }

    @Override
    public boolean markFailed(String taskId, String errorCode, String errorMessage, Instant finishedAt) {
        return jdbcTemplate.update("UPDATE download_task SET status = 'FAILED', error_code = ?, "
                        + "error_message = ?, finished_at = ?, active_key = NULL "
                        + "WHERE id = ? AND status IN ('READY', 'RUNNING')",
                errorCode, truncate(errorMessage, 255), timestamp(finishedAt), taskId) > 0;
    }

    @Override
    public boolean markCancelled(String taskId, Instant finishedAt) {
        return jdbcTemplate.update("UPDATE download_task SET status = 'CANCELLED', finished_at = ?, "
                        + "active_key = NULL WHERE id = ? AND status IN ('READY', 'RUNNING')",
                timestamp(finishedAt), taskId) > 0;
    }

    @Override
    public boolean markLocalFailed(String taskId, String errorCode, String errorMessage, Instant finishedAt) {
        return jdbcTemplate.update("UPDATE download_task SET status = 'FAILED', error_code = ?, "
                        + "error_message = ?, finished_at = ?, active_key = NULL "
                        + "WHERE id = ? AND status <> 'CANCELLED'",
                errorCode, truncate(errorMessage, 255), timestamp(finishedAt), taskId) > 0;
    }

    @Override
    public int markInterrupted(Instant finishedAt) {
        return jdbcTemplate.update("UPDATE download_task SET status = 'FAILED', error_code = 'INTERRUPTED', "
                        + "error_message = '进程重启时下载被中断', finished_at = ?, active_key = NULL "
                        + "WHERE status IN ('READY', 'RUNNING')",
                timestamp(finishedAt));
    }

    private static String activeKey(DownloadTaskRecord task) {
        return task.userId() + "|" + task.recordingId() + "|" + task.providerId() + "|" + task.sourceKey();
    }

    private final RowMapper<DownloadTaskRecord> ROW_MAPPER = (rs, rowNum) -> new DownloadTaskRecord(
            rs.getString("id"),
            rs.getString("user_id"),
            rs.getString("recording_id"),
            rs.getString("provider_id"),
            rs.getString("source_id"),
            rs.getString("source_key"),
            rs.getString("file_name"),
            rs.getString("format"),
            rs.getString("mime_type"),
            rs.getObject("expected_size_bytes", Long.class),
            rs.getLong("bytes_downloaded"),
            rs.getObject("total_bytes", Long.class),
            rs.getString("license"),
            rs.getString("license_url"),
            rs.getString("page_url"),
            DownloadTaskStatus.valueOf(rs.getString("status")),
            rs.getString("error_code"),
            rs.getString("error_message"),
            instant(rs.getTimestamp("created_at")),
            instant(rs.getTimestamp("started_at")),
            instant(rs.getTimestamp("finished_at")));

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max);
    }
}
