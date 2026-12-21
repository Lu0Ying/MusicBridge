package com.musicbridge.recognition;

import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.security.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 候选级端点校验链：格式 → 归属（跨用户按不存在）→ 终态 → 候选 → Mock 拦截。
 */
class CandidateAccessServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-21T00:00:00Z");
    private static final String TASK_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String CANDIDATE_ID = "11111111-1111-4111-8111-111111111111";

    private RecognitionRepository repository;
    private CandidateAccessService service;

    @BeforeEach
    void setUp() {
        repository = mock(RecognitionRepository.class);
        service = new CandidateAccessService(repository, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void invalidRecognitionIdReturnsValidationFailure() {
        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> service.require("local-user", "not-a-uuid", CANDIDATE_ID));

        assertEquals(HttpStatus.BAD_REQUEST, exception.status());
        assertEquals("VALIDATION_FAILED", exception.code());
    }

    @Test
    void invalidCandidateIdReturnsValidationFailure() {
        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> service.require("local-user", TASK_ID, "123"));

        assertEquals(HttpStatus.BAD_REQUEST, exception.status());
        assertEquals("VALIDATION_FAILED", exception.code());
    }

    @Test
    void unknownTaskReturns404() {
        when(repository.findByIdAndUserId(TASK_ID, "local-user")).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> service.require("local-user", TASK_ID, CANDIDATE_ID));
    }

    @Test
    void otherUsersTaskIsTreatedAsNotFound() {
        // 仓储以 userId 为过滤条件，跨用户查询天然返回空；这里固化"不泄露存在性"的语义
        when(repository.findByIdAndUserId(TASK_ID, "other-user")).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> service.require("other-user", TASK_ID, CANDIDATE_ID));
    }

    @Test
    void expiredTaskReturns404() {
        when(repository.findByIdAndUserId(TASK_ID, "local-user"))
                .thenReturn(Optional.of(task(RecognitionTaskStatus.SUCCEEDED, "audd", NOW.minusSeconds(1))));

        assertThrows(ResourceNotFoundException.class,
                () -> service.require("local-user", TASK_ID, CANDIDATE_ID));
    }

    @Test
    void nonSucceededTaskReturns409() {
        when(repository.findByIdAndUserId(TASK_ID, "local-user"))
                .thenReturn(Optional.of(task(RecognitionTaskStatus.RUNNING, "audd", NOW.plusSeconds(86_400))));

        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> service.require("local-user", TASK_ID, CANDIDATE_ID));

        assertEquals(HttpStatus.CONFLICT, exception.status());
        assertEquals("TASK_NOT_SUCCEEDED", exception.code());
    }

    @Test
    void candidateNotBelongingToTaskReturns404() {
        when(repository.findByIdAndUserId(TASK_ID, "local-user"))
                .thenReturn(Optional.of(task(RecognitionTaskStatus.SUCCEEDED, "audd", NOW.plusSeconds(86_400))));
        when(repository.findCandidates(TASK_ID)).thenReturn(List.of(candidate()));

        assertThrows(ResourceNotFoundException.class,
                () -> service.require("local-user", TASK_ID, "22222222-2222-4222-8222-222222222222"));
    }

    @Test
    void mockProviderResultIsRejected() {
        when(repository.findByIdAndUserId(TASK_ID, "local-user"))
                .thenReturn(Optional.of(task(RecognitionTaskStatus.SUCCEEDED, "mock-recognition",
                        NOW.plusSeconds(86_400))));
        when(repository.findCandidates(TASK_ID)).thenReturn(List.of(candidate()));

        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> service.require("local-user", TASK_ID, CANDIDATE_ID));

        assertEquals(HttpStatus.FORBIDDEN, exception.status());
        assertEquals("MOCK_RESULT_NOT_CONFIRMABLE", exception.code());
    }

    @Test
    void mockPrefixMatchingIsCaseInsensitive() {
        when(repository.findByIdAndUserId(TASK_ID, "local-user"))
                .thenReturn(Optional.of(task(RecognitionTaskStatus.SUCCEEDED, "Mock-Recognition",
                        NOW.plusSeconds(86_400))));
        when(repository.findCandidates(TASK_ID)).thenReturn(List.of(candidate()));

        assertThrows(RecognitionApiException.class,
                () -> service.require("local-user", TASK_ID, CANDIDATE_ID));
    }

    @Test
    void succeededTaskReturnsTaskAndCandidate() {
        RecognitionTaskRecord task = task(RecognitionTaskStatus.SUCCEEDED, "audd", NOW.plusSeconds(86_400));
        RecognitionCandidateRecord candidate = candidate();
        when(repository.findByIdAndUserId(TASK_ID, "local-user")).thenReturn(Optional.of(task));
        when(repository.findCandidates(TASK_ID)).thenReturn(List.of(candidate));

        CandidateContext context = service.require("local-user", TASK_ID, CANDIDATE_ID);

        assertSame(task, context.task());
        assertSame(candidate, context.candidate());
        verify(repository).findByIdAndUserId(TASK_ID, "local-user");
    }

    private RecognitionTaskRecord task(RecognitionTaskStatus status, String providerId, Instant expiresAt) {
        return new RecognitionTaskRecord(TASK_ID, "local-user", RecognitionInputType.AUDIO_FINGERPRINT,
                null, null, "f".repeat(64), "dedupe", null, status, providerId, 1, null, null,
                1, 0, "trace", NOW, NOW, NOW, expiresAt);
    }

    private RecognitionCandidateRecord candidate() {
        return new RecognitionCandidateRecord(CANDIDATE_ID, TASK_ID, 0, "晴天", List.of("周杰倫"),
                "葉惠美", 269_000, null, new BigDecimal("0.920"),
                Map.of("ISRC", "TW-A12-03-00001"), null, NOW);
    }
}
