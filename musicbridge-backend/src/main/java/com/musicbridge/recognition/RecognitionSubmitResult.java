package com.musicbridge.recognition;

/**
 * 提交结果；`deduplicated=true` 表示命中已有任务，应返回 200 而非 202。
 */
public record RecognitionSubmitResult(RecognitionTaskRecord task, boolean deduplicated) {
}
