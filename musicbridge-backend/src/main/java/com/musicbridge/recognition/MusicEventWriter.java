package com.musicbridge.recognition;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 音乐事件写入。`dedupe_key` 唯一键保证重试幂等。
 */
@Component
public class MusicEventWriter {

    private static final Logger log = LoggerFactory.getLogger(MusicEventWriter.class);
    private static final String LIBRARY_SOURCE = "RECOGNITION";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public MusicEventWriter(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * 任务进入 SUCCEEDED 时写 RECOGNIZED；记录级失败只告警，不影响任务终态。
     */
    public void writeRecognized(RecognitionTaskRecord task, String providerId,
                                List<RecognitionCandidateRecord> candidates) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("recognitionId", task.id());
        payload.put("providerId", providerId);
        payload.put("candidateCount", candidates.size());
        if (!candidates.isEmpty()) {
            RecognitionCandidateRecord top = candidates.get(0);
            Map<String, Object> topCandidate = new LinkedHashMap<>();
            topCandidate.put("title", top.title());
            topCandidate.put("artists", top.artists());
            topCandidate.put("confidence", top.confidence());
            payload.put("topCandidate", topCandidate);
        }
        try {
            jdbcTemplate.update("INSERT INTO music_event "
                            + "(id, user_id, event_type, recording_id, payload, occurred_at, source, trace_id, dedupe_key) "
                            + "VALUES (?, ?, 'RECOGNIZED', NULL, CAST(? AS JSON), ?, 'RECOGNITION', ?, ?) "
                            + "ON DUPLICATE KEY UPDATE id = id",
                    UUID.randomUUID().toString(), task.userId(), writeJson(payload),
                    Timestamp.from(clock.instant()), task.traceId(), "RECOGNIZED:" + task.id());
        } catch (DataAccessException e) {
            log.warn("RECOGNIZED 事件写入失败 recognitionId={}", task.id(), e);
        }
    }

    /**
     * 确认候选时写 CONFIRMED；dedupe_key 保证重复确认不重复写。
     *
     * @return 该确认事件首次写入时间（重复调用返回原时间）
     */
    public Instant writeConfirmed(String userId, RecognitionTaskRecord task, String candidateId,
                                  String recordingId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("recognitionId", task.id());
        payload.put("candidateId", candidateId);
        payload.put("recordingId", recordingId);
        String dedupeKey = "CONFIRMED:" + candidateId;
        Instant occurredAt = clock.instant();
        insertEvent(userId, "CONFIRMED", recordingId, payload, task.traceId(), dedupeKey, occurredAt);
        return findOccurredAt(dedupeKey).orElse(occurredAt);
    }

    /** 可选入库事件；dedupe_key 以"用户 + Recording"为幂等键。 */
    public void writeAddedToLibrary(String userId, RecognitionTaskRecord task, String candidateId,
                                    String recordingId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("recognitionId", task.id());
        payload.put("candidateId", candidateId);
        payload.put("recordingId", recordingId);
        payload.put("source", LIBRARY_SOURCE);
        insertEvent(userId, "ADDED_TO_LIBRARY", recordingId, payload, task.traceId(),
                "ADDED_TO_LIBRARY:" + userId + ":" + recordingId, clock.instant());
    }

    private void insertEvent(String userId, String eventType, String recordingId, Map<String, Object> payload,
                             String traceId, String dedupeKey, Instant occurredAt) {
        try {
            jdbcTemplate.update("INSERT INTO music_event "
                            + "(id, user_id, event_type, recording_id, payload, occurred_at, source, trace_id, dedupe_key) "
                            + "VALUES (?, ?, ?, ?, CAST(? AS JSON), ?, 'RECOGNITION', ?, ?) "
                            + "ON DUPLICATE KEY UPDATE id = id",
                    UUID.randomUUID().toString(), userId, eventType, recordingId, writeJson(payload),
                    Timestamp.from(occurredAt), traceId, dedupeKey);
        } catch (DataAccessException e) {
            log.warn("{} 事件写入失败 dedupeKey={}", eventType, dedupeKey, e);
        }
    }

    private Optional<Instant> findOccurredAt(String dedupeKey) {
        try {
            return jdbcTemplate.query("SELECT occurred_at FROM music_event WHERE dedupe_key = ?",
                            (rs, rowNum) -> rs.getTimestamp("occurred_at").toInstant(), dedupeKey)
                    .stream().findFirst();
        } catch (DataAccessException e) {
            log.warn("事件时间读取失败 dedupeKey={}", dedupeKey, e);
            return Optional.empty();
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("音乐事件序列化失败", e);
        }
    }
}
