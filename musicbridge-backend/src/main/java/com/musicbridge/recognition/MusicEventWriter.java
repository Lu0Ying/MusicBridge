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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 音乐事件写入。`dedupe_key` 唯一键保证重试幂等。
 */
@Component
public class MusicEventWriter {

    private static final Logger log = LoggerFactory.getLogger(MusicEventWriter.class);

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

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("音乐事件序列化失败", e);
        }
    }
}
