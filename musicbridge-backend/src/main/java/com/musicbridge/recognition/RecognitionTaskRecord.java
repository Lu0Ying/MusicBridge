package com.musicbridge.recognition;

import com.musicbridge.provider.recognition.RecognitionInputType;

import java.time.Instant;

/**
 * 识曲任务持久化记录；不含指纹原文与音频内容。
 */
public record RecognitionTaskRecord(
        String id,
        String userId,
        RecognitionInputType inputType,
        String clipId,
        String consentId,
        String fingerprintSha256,
        String dedupeKey,
        String languageHint,
        RecognitionTaskStatus status,
        String providerId,
        int candidateCount,
        String errorCode,
        String errorMessage,
        int externalCalls,
        int switches,
        String traceId,
        Instant requestedAt,
        Instant startedAt,
        Instant finishedAt,
        Instant expiresAt) {
}
