package com.musicbridge.recognition;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 识别历史 JDBC 仓储。
 */
@Repository
public class JdbcRecognitionHistoryRepository implements RecognitionHistoryRepository {

    private static final String COLUMNS = "id, user_id, recognition_id, status, recording_id, title, "
            + "artists, album, provider_id, error_code, recognized_at";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public JdbcRecognitionHistoryRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public void upsert(RecognitionHistoryRecord record) {
        jdbcTemplate.update("INSERT INTO recognition_history (" + COLUMNS + ") "
                        + "VALUES (?, ?, ?, ?, ?, ?, CAST(? AS JSON), ?, ?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE id = id",
                record.id(), record.userId(), record.recognitionId(), record.status(),
                record.recordingId(), record.title(), writeJson(record.artists()), record.album(),
                record.providerId(), record.errorCode(), Timestamp.from(record.recognizedAt()));
    }

    @Override
    public int linkRecording(String userId, String recognitionId, String recordingId) {
        return jdbcTemplate.update("UPDATE recognition_history SET recording_id = ? "
                        + "WHERE user_id = ? AND recognition_id = ? AND recording_id IS NULL",
                recordingId, userId, recognitionId);
    }

    @Override
    public List<RecognitionHistoryRecord> findPage(String userId, String status, int offset, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS
                + " FROM recognition_history WHERE user_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(userId);
        if (status != null) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        sql.append(" ORDER BY recognized_at DESC, id DESC LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(sql.toString(), ROW_MAPPER, args.toArray());
    }

    @Override
    public long count(String userId, String status) {
        String sql = "SELECT COUNT(*) FROM recognition_history WHERE user_id = ?"
                + (status == null ? "" : " AND status = ?");
        Long count = status == null
                ? jdbcTemplate.queryForObject(sql, Long.class, userId)
                : jdbcTemplate.queryForObject(sql, Long.class, userId, status);
        return count == null ? 0 : count;
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("识别历史 artists 序列化失败", e);
        }
    }

    private List<String> readStringList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("识别历史 artists 解析失败", e);
        }
    }

    private final RowMapper<RecognitionHistoryRecord> ROW_MAPPER = (rs, rowNum) -> new RecognitionHistoryRecord(
            rs.getString("id"),
            rs.getString("user_id"),
            rs.getString("recognition_id"),
            rs.getString("status"),
            rs.getString("recording_id"),
            rs.getString("title"),
            readStringList(rs.getString("artists")),
            rs.getString("album"),
            rs.getString("provider_id"),
            rs.getString("error_code"),
            toInstant(rs.getTimestamp("recognized_at")));

    private static java.time.Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
