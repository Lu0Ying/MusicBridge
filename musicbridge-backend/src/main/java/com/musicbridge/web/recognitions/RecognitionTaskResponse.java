package com.musicbridge.web.recognitions;

import com.musicbridge.recognition.RecognitionCandidateRecord;
import com.musicbridge.recognition.RecognitionTaskRecord;
import com.musicbridge.recognition.RecognitionTaskStatus;
import com.musicbridge.recognition.RecognitionTaskView;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 任务状态与结果响应体（契约 3.2）。
 */
public record RecognitionTaskResponse(
        String recognitionId,
        String status,
        String inputType,
        String clipId,
        Instant requestedAt,
        Instant startedAt,
        Instant finishedAt,
        Instant expiresAt,
        String providerId,
        boolean mock,
        boolean cacheHit,
        boolean stale,
        int externalCalls,
        int switches,
        List<Candidate> candidates,
        Error error) {

    public static RecognitionTaskResponse from(RecognitionTaskView view) {
        RecognitionTaskRecord task = view.task();
        return new RecognitionTaskResponse(
                task.id(),
                task.status().name(),
                task.inputType().name(),
                task.clipId(),
                task.requestedAt(),
                task.startedAt(),
                task.finishedAt(),
                task.expiresAt(),
                task.providerId(),
                task.providerId() != null && task.providerId().toLowerCase(java.util.Locale.ROOT)
                        .startsWith("mock-"),
                false,
                false,
                task.externalCalls(),
                task.switches(),
                view.candidates().stream().map(Candidate::from).toList(),
                Error.from(task));
    }

    public record Candidate(String candidateId,
                            String title,
                            List<String> artists,
                            String album,
                            Integer durationMs,
                            LocalDate candidateReleaseHint,
                            BigDecimal confidence,
                            Map<String, String> externalIds,
                            String recordingId) {

        static Candidate from(RecognitionCandidateRecord record) {
            return new Candidate(record.id(), record.title(), record.artists(), record.album(),
                    record.durationMs(), record.candidateReleaseHint(), record.confidence(),
                    record.externalIds(), record.recordingId());
        }
    }

    public record Error(String code,
                        String message,
                        boolean retryable,
                        Map<String, Object> details,
                        String source,
                        String timestamp) {

        static Error from(RecognitionTaskRecord task) {
            if (task.status() != RecognitionTaskStatus.FAILED
                    && task.status() != RecognitionTaskStatus.CANCELLED) {
                return null;
            }
            if (task.errorCode() == null) {
                return null;
            }
            return new Error(task.errorCode(),
                    TaskErrorMessages.message(task.errorCode(), task.errorMessage()),
                    retryable(task.errorCode()),
                    java.util.Map.of(),
                    "recognition",
                    task.finishedAt() == null ? null : task.finishedAt().toString());
        }

        private static boolean retryable(String code) {
            return switch (code) {
                case "PROVIDER_UNAVAILABLE", "PROVIDER_RATE_LIMITED", "PROVIDER_TIMEOUT",
                     "PROVIDER_NETWORK_ERROR", "BUDGET_EXCEEDED", "TIMEOUT",
                     "INTERRUPTED_RESTART" -> true;
                default -> false;
            };
        }
    }
}
