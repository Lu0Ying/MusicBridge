package com.musicbridge.recognition;

import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.web.InvalidRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 识别历史服务：状态快照、Mock 隔离、幂等写入与分页过滤。
 */
class RecognitionHistoryServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");
    private static final String TASK_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";

    private RecognitionHistoryRepository repository;
    private RecognitionHistoryService service;

    @BeforeEach
    void setUp() {
        repository = mock(RecognitionHistoryRepository.class);
        service = new RecognitionHistoryService(repository, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void recordsSucceededSnapshotWithTopCandidate() {
        RecognitionCandidateRecord top = new RecognitionCandidateRecord(
                "11111111-1111-4111-8111-111111111111", TASK_ID, 0, "晴天",
                List.of("周杰伦"), "叶惠美", 269_000, null, new BigDecimal("0.990"),
                Map.of("ISRC", "isrc-1"), null, NOW);

        service.recordTerminal(task(RecognitionTaskStatus.SUCCEEDED), RecognitionTaskStatus.SUCCEEDED,
                "audd", null, top);

        ArgumentCaptor<RecognitionHistoryRecord> captor = ArgumentCaptor.forClass(RecognitionHistoryRecord.class);
        verify(repository).upsert(captor.capture());
        RecognitionHistoryRecord saved = captor.getValue();
        assertEquals("user-1", saved.userId());
        assertEquals(TASK_ID, saved.recognitionId());
        assertEquals("SUCCEEDED", saved.status());
        assertEquals("晴天", saved.title());
        assertEquals(List.of("周杰伦"), saved.artists());
        assertEquals("叶惠美", saved.album());
        assertEquals("audd", saved.providerId());
        assertNull(saved.recordingId());
        assertEquals(NOW, saved.recognizedAt());
    }

    @Test
    void mockProviderResultsAreNeverRecorded() {
        RecognitionCandidateRecord top = new RecognitionCandidateRecord(
                "c1", TASK_ID, 0, "示例", List.of("Mock"), null, null, null, null, Map.of(), null, NOW);

        service.recordTerminal(task(RecognitionTaskStatus.SUCCEEDED), RecognitionTaskStatus.SUCCEEDED,
                "mock-recognition", null, top);

        verify(repository, never()).upsert(any());
    }

    @Test
    void noMatchAndFailedRecordStatusWithoutSongData() {
        service.recordTerminal(task(RecognitionTaskStatus.NO_MATCH), RecognitionTaskStatus.NO_MATCH,
                "audd", null, null);
        service.recordTerminal(task(RecognitionTaskStatus.FAILED), RecognitionTaskStatus.FAILED,
                "audd", "PROVIDER_RATE_LIMITED", null);

        ArgumentCaptor<RecognitionHistoryRecord> captor = ArgumentCaptor.forClass(RecognitionHistoryRecord.class);
        verify(repository, org.mockito.Mockito.times(2)).upsert(captor.capture());
        assertEquals("NO_MATCH", captor.getAllValues().get(0).status());
        assertNull(captor.getAllValues().get(0).title());
        assertEquals("FAILED", captor.getAllValues().get(1).status());
        assertEquals("PROVIDER_RATE_LIMITED", captor.getAllValues().get(1).errorCode());
    }

    @Test
    void pendingAndCancelledAreNotRecorded() {
        service.recordTerminal(task(RecognitionTaskStatus.PENDING), RecognitionTaskStatus.PENDING,
                null, null, null);
        service.recordTerminal(task(RecognitionTaskStatus.CANCELLED), RecognitionTaskStatus.CANCELLED,
                null, "CLIP_EXPIRED", null);

        verify(repository, never()).upsert(any());
    }

    @Test
    void linkRecordingDelegatesWithUserIsolation() {
        service.linkRecording("user-1", TASK_ID, "rec-1");
        verify(repository).linkRecording("user-1", TASK_ID, "rec-1");
    }

    @Test
    void pageValidatesPaginationAndStatus() {
        when(repository.count("user-1", "SUCCEEDED")).thenReturn(1L);
        when(repository.findPage("user-1", "SUCCEEDED", 0, 20)).thenReturn(List.of(
                new RecognitionHistoryRecord("h1", "user-1", TASK_ID, "SUCCEEDED", "rec-1",
                        "晴天", List.of("周杰伦"), "叶惠美", "audd", null, NOW)));

        RecognitionHistoryPage page = service.page("user-1", 0, 20, "succeeded");

        assertEquals(1, page.items().size());
        assertEquals(1, page.totalPages());
        verify(repository).findPage("user-1", "SUCCEEDED", 0, 20);

        assertThrows(InvalidRequestException.class, () -> service.page("user-1", -1, 20, null));
        assertThrows(InvalidRequestException.class, () -> service.page("user-1", 0, 101, null));
        assertThrows(InvalidRequestException.class, () -> service.page("user-1", 0, 20, "PENDING"));
    }

    private RecognitionTaskRecord task(RecognitionTaskStatus status) {
        return new RecognitionTaskRecord(TASK_ID, "user-1", RecognitionInputType.RAW_AUDIO,
                "clip-1", "consent-1", null, "dedupe-1", null, status, "audd", 1, null, null,
                0, 0, "trace-1", NOW.minusSeconds(1), NOW.minusSeconds(1), NOW, NOW.plusSeconds(86_400));
    }
}
