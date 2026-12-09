package com.musicbridge.recognition;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.provider.recognition.RecognitionInputType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 识曲任务与候选 JDBC 仓储。
 */
@Repository
public class JdbcRecognitionRepository implements RecognitionRepository {

    private static final String TASK_COLUMNS = "id, user_id, input_type, clip_id, consent_id, fingerprint_sha256, "
            + "dedupe_key, language_hint, status, provider_id, candidate_count, error_code, error_message, "
            + "external_calls, switches, trace_id, requested_at, started_at, finished_at, expires_at";

    private static final String CANDIDATE_COLUMNS = "id, task_id, seq, title, artists, album, duration_ms, "
            + "candidate_release_hint, confidence, external_ids, recording_id, created_at";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public JdbcRecognitionRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public void insertTask(RecognitionTaskRecord task) {
        jdbcTemplate.update("INSERT INTO recognition_task (" + TASK_COLUMNS
                        + ", active_marker) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1)",
                task.id(), task.userId(), task.inputType().name(), task.clipId(), task.consentId(),
                task.fingerprintSha256(), task.dedupeKey(), task.languageHint(), task.status().name(),
                task.providerId(), task.candidateCount(), task.errorCode(), task.errorMessage(),
                task.externalCalls(), task.switches(), task.traceId(), Timestamp.from(task.requestedAt()),
                nullableTimestamp(task.startedAt()), nullableTimestamp(task.finishedAt()),
                Timestamp.from(task.expiresAt()));
    }

    @Override
    public Optional<RecognitionTaskRecord> findById(String id) {
        return jdbcTemplate.query("SELECT " + TASK_COLUMNS + " FROM recognition_task WHERE id = ?",
                TASK_ROW_MAPPER, id).stream().findFirst();
    }

    @Override
    public Optional<RecognitionTaskRecord> findByIdAndUserId(String id, String userId) {
        return jdbcTemplate.query("SELECT " + TASK_COLUMNS
                        + " FROM recognition_task WHERE id = ? AND user_id = ?",
                TASK_ROW_MAPPER, id, userId).stream().findFirst();
    }

    @Override
    public Optional<RecognitionTaskRecord> findActive(String userId, String dedupeKey) {
        return jdbcTemplate.query("SELECT " + TASK_COLUMNS
                        + " FROM recognition_task WHERE user_id = ? AND dedupe_key = ? AND active_marker = 1",
                TASK_ROW_MAPPER, userId, dedupeKey).stream().findFirst();
    }

    @Override
    public Optional<RecognitionTaskRecord> findLatest(String userId, String dedupeKey) {
        return jdbcTemplate.query("SELECT " + TASK_COLUMNS
                        + " FROM recognition_task WHERE user_id = ? AND dedupe_key = ? "
                        + "ORDER BY requested_at DESC LIMIT 1",
                TASK_ROW_MAPPER, userId, dedupeKey).stream().findFirst();
    }

    @Override
    public int countActiveByUserId(String userId) {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM recognition_task "
                        + "WHERE user_id = ? AND active_marker = 1",
                Integer.class, userId);
        return count == null ? 0 : count;
    }

    @Override
    public boolean markRunning(String id, Instant startedAt) {
        int updated = jdbcTemplate.update("UPDATE recognition_task SET status = 'RUNNING', started_at = ? "
                        + "WHERE id = ? AND status = 'PENDING'",
                Timestamp.from(startedAt), id);
        return updated > 0;
    }

    @Override
    public boolean markTerminal(String id, RecognitionTaskStatus status, String providerId, int candidateCount,
                                String errorCode, String errorMessage, int externalCalls, int switches,
                                Instant finishedAt) {
        int updated = jdbcTemplate.update("UPDATE recognition_task SET status = ?, provider_id = ?, "
                        + "candidate_count = ?, error_code = ?, error_message = ?, external_calls = ?, switches = ?, "
                        + "finished_at = ?, active_marker = NULL WHERE id = ? AND status IN ('PENDING', 'RUNNING')",
                status.name(), providerId, candidateCount, errorCode, errorMessage, externalCalls, switches,
                Timestamp.from(finishedAt), id);
        return updated > 0;
    }

    @Override
    public void insertCandidates(List<RecognitionCandidateRecord> candidates) {
        for (RecognitionCandidateRecord candidate : candidates) {
            jdbcTemplate.update("INSERT INTO recognition_candidate (" + CANDIDATE_COLUMNS + ") "
                            + "VALUES (?, ?, ?, ?, CAST(? AS JSON), ?, ?, ?, ?, CAST(? AS JSON), ?, ?)",
                    candidate.id(), candidate.taskId(), candidate.seq(), candidate.title(),
                    writeJson(candidate.artists()), candidate.album(), candidate.durationMs(),
                    candidate.candidateReleaseHint() == null ? null : Date.valueOf(candidate.candidateReleaseHint()),
                    candidate.confidence(), writeJson(candidate.externalIds()), candidate.recordingId(),
                    Timestamp.from(candidate.createdAt()));
        }
    }

    @Override
    public List<RecognitionCandidateRecord> findCandidates(String taskId) {
        return jdbcTemplate.query("SELECT " + CANDIDATE_COLUMNS
                        + " FROM recognition_candidate WHERE task_id = ? ORDER BY seq ASC",
                CANDIDATE_ROW_MAPPER, taskId);
    }

    @Override
    public Optional<RecognitionCandidateRecord> findCandidateForUpdate(String candidateId, String taskId) {
        return jdbcTemplate.query("SELECT " + CANDIDATE_COLUMNS
                        + " FROM recognition_candidate WHERE id = ? AND task_id = ? FOR UPDATE",
                CANDIDATE_ROW_MAPPER, candidateId, taskId).stream().findFirst();
    }

    @Override
    public void linkCandidateRecording(String candidateId, String recordingId) {
        jdbcTemplate.update("UPDATE recognition_candidate SET recording_id = ? "
                + "WHERE id = ? AND recording_id IS NULL", recordingId, candidateId);
    }

    @Override
    public List<RecognitionTaskRecord> findPending() {
        return jdbcTemplate.query("SELECT " + TASK_COLUMNS
                        + " FROM recognition_task WHERE status = 'PENDING' ORDER BY requested_at ASC",
                TASK_ROW_MAPPER);
    }

    @Override
    public int failRunningAfterRestart(Instant now, String errorCode, String errorMessage) {
        return jdbcTemplate.update("UPDATE recognition_task SET status = 'FAILED', error_code = ?, "
                        + "error_message = ?, finished_at = ?, active_marker = NULL WHERE status = 'RUNNING'",
                errorCode, errorMessage, Timestamp.from(now));
    }

    @Override
    public int deleteExpired(Instant now, int limit) {
        return jdbcTemplate.update("DELETE FROM recognition_task WHERE expires_at <= ? "
                + "ORDER BY expires_at ASC LIMIT ?", Timestamp.from(now), limit);
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("识别候选序列化失败", e);
        }
    }

    private static Timestamp nullableTimestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static final RowMapper<RecognitionTaskRecord> TASK_ROW_MAPPER = (rs, rowNum) -> new RecognitionTaskRecord(
            rs.getString("id"),
            rs.getString("user_id"),
            RecognitionInputType.valueOf(rs.getString("input_type")),
            rs.getString("clip_id"),
            rs.getString("consent_id"),
            rs.getString("fingerprint_sha256"),
            rs.getString("dedupe_key"),
            rs.getString("language_hint"),
            RecognitionTaskStatus.valueOf(rs.getString("status")),
            rs.getString("provider_id"),
            rs.getInt("candidate_count"),
            rs.getString("error_code"),
            rs.getString("error_message"),
            rs.getInt("external_calls"),
            rs.getInt("switches"),
            rs.getString("trace_id"),
            rs.getTimestamp("requested_at").toInstant(),
            toInstant(rs.getTimestamp("started_at")),
            toInstant(rs.getTimestamp("finished_at")),
            rs.getTimestamp("expires_at").toInstant());

    private final RowMapper<RecognitionCandidateRecord> CANDIDATE_ROW_MAPPER = (rs, rowNum) ->
            new RecognitionCandidateRecord(
                    rs.getString("id"),
                    rs.getString("task_id"),
                    rs.getInt("seq"),
                    rs.getString("title"),
                    readStringList(rs.getString("artists")),
                    rs.getString("album"),
                    rs.getObject("duration_ms", Integer.class),
                    toLocalDate(rs.getDate("candidate_release_hint")),
                    rs.getBigDecimal("confidence"),
                    readStringMap(rs.getString("external_ids")),
                    rs.getString("recording_id"),
                    rs.getTimestamp("created_at").toInstant());

    private List<String> readStringList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("识别候选 artists 解析失败", e);
        }
    }

    private Map<String, String> readStringMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, String>>() {
            });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("识别候选 external_ids 解析失败", e);
        }
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static LocalDate toLocalDate(Date date) {
        return date == null ? null : date.toLocalDate();
    }
}
