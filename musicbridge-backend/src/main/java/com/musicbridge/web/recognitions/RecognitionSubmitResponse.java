package com.musicbridge.web.recognitions;

import java.time.Instant;

/**
 * 提交识曲任务的响应体（契约 2.4）。
 */
public record RecognitionSubmitResponse(
        String recognitionId,
        String status,
        String inputType,
        boolean deduplicated,
        Instant requestedAt,
        Instant expiresAt,
        long pollAfterMs,
        String pollUrl) {
}
