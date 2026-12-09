package com.musicbridge.recognition;

import java.time.Instant;

/**
 * 确认结果；重复调用返回同一 `recordingId` 与首次确认时间。
 */
public record RecognitionConfirmResult(
        String recognitionId,
        String candidateId,
        String recordingId,
        boolean addedToLibrary,
        Instant confirmedAt) {
}
