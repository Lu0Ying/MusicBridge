package com.musicbridge.web.recognitions;

import com.musicbridge.recognition.RecognitionConfirmResult;

import java.time.Instant;

/**
 * 确认端点响应（契约 4.3）。
 */
public record RecognitionConfirmResponse(
        String recognitionId,
        String candidateId,
        String recordingId,
        boolean addedToLibrary,
        Instant confirmedAt) {

    public static RecognitionConfirmResponse from(RecognitionConfirmResult result) {
        return new RecognitionConfirmResponse(result.recognitionId(), result.candidateId(),
                result.recordingId(), result.addedToLibrary(), result.confirmedAt());
    }
}
