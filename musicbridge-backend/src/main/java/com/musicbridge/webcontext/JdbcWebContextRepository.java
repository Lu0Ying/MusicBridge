package com.musicbridge.webcontext;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 网页上下文 JDBC 仓储。
 */
@Repository
public class JdbcWebContextRepository implements WebContextRepository {

    private static final String COLUMNS = "id, user_id, client_context_id, page_title, page_url, "
            + "page_origin, video_title, playback_position_ms, captured_at, recording_id, "
            + "created_at, updated_at";

    private final JdbcTemplate jdbcTemplate;

    public JdbcWebContextRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void insert(WebContextRecord record) {
        jdbcTemplate.update("INSERT INTO web_context (id, user_id, client_context_id, page_title, "
                        + "page_url, page_origin, video_title, playback_position_ms, captured_at, "
                        + "recording_id, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                record.id(), record.userId(), record.clientContextId(), record.pageTitle(),
                record.pageUrl(), record.pageOrigin(), record.videoTitle(),
                record.playbackPositionMs(), Timestamp.from(record.capturedAt()),
                record.recordingId(), Timestamp.from(record.createdAt()),
                Timestamp.from(record.updatedAt()));
    }

    @Override
    public Optional<WebContextRecord> findByClientId(String userId, String clientContextId) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM web_context "
                        + "WHERE user_id = ? AND client_context_id = ?",
                ROW_MAPPER, userId, clientContextId).stream().findFirst();
    }

    @Override
    public Optional<WebContextRecord> findByIdAndUserId(String id, String userId) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM web_context "
                        + "WHERE id = ? AND user_id = ?",
                ROW_MAPPER, id, userId).stream().findFirst();
    }

    @Override
    public long count(String userId, String recordingId) {
        Long count = recordingId == null
                ? jdbcTemplate.queryForObject("SELECT COUNT(*) FROM web_context WHERE user_id = ?",
                Long.class, userId)
                : jdbcTemplate.queryForObject("SELECT COUNT(*) FROM web_context "
                + "WHERE user_id = ? AND recording_id = ?", Long.class, userId, recordingId);
        return count == null ? 0 : count;
    }

    @Override
    public List<WebContextRecord> findPage(String userId, String recordingId, int offset, int limit) {
        if (recordingId == null) {
            return jdbcTemplate.query("SELECT " + COLUMNS + " FROM web_context "
                            + "WHERE user_id = ? ORDER BY captured_at DESC, id DESC LIMIT ? OFFSET ?",
                    ROW_MAPPER, userId, limit, offset);
        }
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM web_context "
                        + "WHERE user_id = ? AND recording_id = ? "
                        + "ORDER BY captured_at DESC, id DESC LIMIT ? OFFSET ?",
                ROW_MAPPER, userId, recordingId, limit, offset);
    }

    @Override
    public boolean linkRecording(String userId, String id, String recordingId) {
        int updated = jdbcTemplate.update("UPDATE web_context SET recording_id = ?, "
                + "updated_at = CURRENT_TIMESTAMP(3) WHERE id = ? AND user_id = ?",
                recordingId, id, userId);
        if (updated > 0) {
            return true;
        }
        return findByIdAndUserId(id, userId).isPresent();
    }

    @Override
    public boolean unlinkRecording(String userId, String id) {
        int updated = jdbcTemplate.update("UPDATE web_context SET recording_id = NULL, "
                + "updated_at = CURRENT_TIMESTAMP(3) WHERE id = ? AND user_id = ?", id, userId);
        if (updated > 0) {
            return true;
        }
        return findByIdAndUserId(id, userId).isPresent();
    }

    private final RowMapper<WebContextRecord> ROW_MAPPER = (rs, rowNum) -> new WebContextRecord(
            rs.getString("id"),
            rs.getString("user_id"),
            rs.getString("client_context_id"),
            rs.getString("page_title"),
            rs.getString("page_url"),
            rs.getString("page_origin"),
            rs.getString("video_title"),
            rs.getObject("playback_position_ms", Integer.class),
            toInstant(rs.getTimestamp("captured_at")),
            rs.getString("recording_id"),
            toInstant(rs.getTimestamp("created_at")),
            toInstant(rs.getTimestamp("updated_at")));

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
