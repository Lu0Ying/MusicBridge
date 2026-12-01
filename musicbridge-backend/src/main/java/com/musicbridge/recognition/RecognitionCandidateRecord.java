package com.musicbridge.recognition;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 识曲候选持久化记录；不保存 `debugReference` 与 Provider 原始响应。
 *
 * @param seq 返回顺序，同一任务内唯一
 */
public record RecognitionCandidateRecord(
        String id,
        String taskId,
        int seq,
        String title,
        List<String> artists,
        String album,
        Integer durationMs,
        LocalDate candidateReleaseHint,
        BigDecimal confidence,
        Map<String, String> externalIds,
        String recordingId,
        Instant createdAt) {
}
