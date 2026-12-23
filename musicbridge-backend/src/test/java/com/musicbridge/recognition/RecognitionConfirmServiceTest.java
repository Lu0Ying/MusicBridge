package com.musicbridge.recognition;

import com.musicbridge.catalog.CatalogRecordingRecord;
import com.musicbridge.catalog.CatalogReleaseRecord;
import com.musicbridge.catalog.CatalogReleaseTrackRecord;
import com.musicbridge.catalog.CatalogRepository;
import com.musicbridge.catalog.CatalogWorkRecord;
import com.musicbridge.catalog.ExternalRefRecord;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.security.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 确认服务：状态/归属校验、四层写入、外部 ID 复用、入库与事件幂等。
 */
class RecognitionConfirmServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    private static final String TASK_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String CANDIDATE_ID = "11111111-1111-4111-8111-111111111111";
    private static final String RECORDING_ID = "22222222-2222-4222-8222-222222222222";
    /** 非 Mock Provider 的标识；仅用于构造任务记录，不涉及任何真实 Provider 调用 */
    private static final String REAL_PROVIDER_ID = "audd";

    private RecognitionRepository recognitionRepository;
    private CatalogRepository catalogRepository;
    private MusicEventWriter eventWriter;
    private RecognitionHistoryService historyService;
    private RecognitionConfirmService service;

    @BeforeEach
    void setUp() {
        recognitionRepository = mock(RecognitionRepository.class);
        catalogRepository = mock(CatalogRepository.class);
        eventWriter = mock(MusicEventWriter.class);
        historyService = mock(RecognitionHistoryService.class);
        service = new RecognitionConfirmService(recognitionRepository, catalogRepository, eventWriter,
                historyService, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void createsPlaceholderWorkRecordingAndExternalRefs() {
        givenTask(RecognitionTaskStatus.SUCCEEDED, NOW.plusSeconds(86_400));
        givenCandidate(null, Map.of("MBID", "mb-1", "ISRC", "isrc-1"));
        when(catalogRepository.findRecordingIdByExternalId(anyString(), anyString())).thenReturn(Optional.empty());
        when(eventWriter.writeConfirmed(eq("user-1"), any(), eq(CANDIDATE_ID), anyString())).thenReturn(NOW);

        RecognitionConfirmResult result = service.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, null));

        assertNotNull(result.recordingId());
        assertFalse(result.addedToLibrary());
        assertEquals(NOW, result.confirmedAt());

        ArgumentCaptor<CatalogWorkRecord> workCaptor = ArgumentCaptor.forClass(CatalogWorkRecord.class);
        verify(catalogRepository).insertWork(workCaptor.capture());
        CatalogWorkRecord work = workCaptor.getValue();
        assertTrue(work.localPlaceholder());
        assertEquals("LOCAL", work.sourceProvider());
        assertEquals("晴天", work.title());

        ArgumentCaptor<CatalogRecordingRecord> recordingCaptor =
                ArgumentCaptor.forClass(CatalogRecordingRecord.class);
        verify(catalogRepository).insertRecording(recordingCaptor.capture());
        CatalogRecordingRecord recording = recordingCaptor.getValue();
        assertEquals(work.id(), recording.workId());
        assertEquals(CANDIDATE_ID, recording.sourceRecordId());
        assertEquals("ORIGINAL", recording.versionType());
        assertEquals(List.of("周杰伦"), recording.artists());

        ArgumentCaptor<ExternalRefRecord> refCaptor = ArgumentCaptor.forClass(ExternalRefRecord.class);
        verify(catalogRepository, times(2)).insertExternalRef(refCaptor.capture());
        ExternalRefRecord mbid = refCaptor.getAllValues().stream()
                .filter(ref -> "MBID".equals(ref.idType())).findFirst().orElseThrow();
        assertTrue(mbid.primary());
        assertEquals("RECORDING", mbid.entityType());
        assertEquals(recording.id(), mbid.entityId());
        // V7 留痕列：来源记录取本地候选 ID，许可未知保持 null，不补造
        assertEquals(CANDIDATE_ID, mbid.sourceRecordId());
        assertNull(mbid.sourceLicense());
        assertEquals(NOW, mbid.retrievedAt());
        ExternalRefRecord isrc = refCaptor.getAllValues().stream()
                .filter(ref -> "ISRC".equals(ref.idType())).findFirst().orElseThrow();
        assertFalse(isrc.primary());

        verify(recognitionRepository).linkCandidateRecording(CANDIDATE_ID, recording.id());
        verify(catalogRepository, never()).addToUserLibrary(any(), any(), any(), any());
        verify(eventWriter, never()).writeAddedToLibrary(any(), any(), any(), any());
    }

    @Test
    void placeholderReleaseKeepsCandidateAlbumAndReleaseDate() {
        LocalDate releaseHint = LocalDate.parse("2003-07-31");
        givenTask(RecognitionTaskStatus.SUCCEEDED, NOW.plusSeconds(86_400));
        givenCandidate(null, Map.of(), "叶惠美", releaseHint);
        when(catalogRepository.findRecordingIdByExternalId(anyString(), anyString())).thenReturn(Optional.empty());
        when(eventWriter.writeConfirmed(eq("user-1"), any(), eq(CANDIDATE_ID), anyString())).thenReturn(NOW);

        RecognitionConfirmResult result = service.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, true));

        ArgumentCaptor<CatalogReleaseRecord> releaseCaptor =
                ArgumentCaptor.forClass(CatalogReleaseRecord.class);
        verify(catalogRepository).insertRelease(releaseCaptor.capture());
        CatalogReleaseRecord release = releaseCaptor.getValue();
        assertEquals("叶惠美", release.title());
        assertEquals(releaseHint, release.releaseDate());
        // 占位必须显式标记，且不写任何“外部已核实”的特征字段
        assertTrue(release.localPlaceholder());
        assertEquals("LOCAL", release.sourceProvider());
        assertEquals(CANDIDATE_ID, release.sourceRecordId());
        assertNull(release.status());
        assertNull(release.country());
        assertNull(release.mediumFormat());

        ArgumentCaptor<CatalogReleaseTrackRecord> trackCaptor =
                ArgumentCaptor.forClass(CatalogReleaseTrackRecord.class);
        verify(catalogRepository).insertReleaseTrack(trackCaptor.capture());
        CatalogReleaseTrackRecord track = trackCaptor.getValue();
        assertEquals(release.id(), track.releaseId());
        assertEquals(result.recordingId(), track.recordingId());
        assertEquals(1, track.discNumber());
        assertEquals(1, track.trackNumber());
        assertEquals(0, track.position());
        assertEquals(Integer.valueOf(269_000), track.durationMs());
    }

    @Test
    void candidateWithoutAlbumCreatesNoRelease() {
        givenTask(RecognitionTaskStatus.SUCCEEDED, NOW.plusSeconds(86_400));
        givenCandidate(null, Map.of(), null, null);
        when(catalogRepository.findRecordingIdByExternalId(anyString(), anyString())).thenReturn(Optional.empty());
        when(eventWriter.writeConfirmed(eq("user-1"), any(), eq(CANDIDATE_ID), anyString())).thenReturn(NOW);

        service.confirm("user-1", TASK_ID, new RecognitionConfirmCommand(CANDIDATE_ID, true));

        // 没有专辑名时不建空标题 Release，也不建 ReleaseTrack
        verify(catalogRepository, never()).insertRelease(any());
        verify(catalogRepository, never()).insertReleaseTrack(any());
    }

    @Test
    void blankAlbumIsTreatedAsNoAlbum() {
        givenTask(RecognitionTaskStatus.SUCCEEDED, NOW.plusSeconds(86_400));
        givenCandidate(null, Map.of(), "   ", null);
        when(catalogRepository.findRecordingIdByExternalId(anyString(), anyString())).thenReturn(Optional.empty());
        when(eventWriter.writeConfirmed(eq("user-1"), any(), eq(CANDIDATE_ID), anyString())).thenReturn(NOW);

        service.confirm("user-1", TASK_ID, new RecognitionConfirmCommand(CANDIDATE_ID, true));

        verify(catalogRepository, never()).insertRelease(any());
        verify(catalogRepository, never()).insertReleaseTrack(any());
    }

    @Test
    void addToLibraryWritesLibraryRowAndEvent() {
        givenTask(RecognitionTaskStatus.SUCCEEDED, NOW.plusSeconds(86_400));
        givenCandidate(RECORDING_ID, Map.of());
        when(catalogRepository.isInUserLibrary("user-1", RECORDING_ID)).thenReturn(true);
        when(eventWriter.writeConfirmed(eq("user-1"), any(), eq(CANDIDATE_ID), eq(RECORDING_ID))).thenReturn(NOW);

        RecognitionConfirmResult result = service.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, true));

        assertEquals(RECORDING_ID, result.recordingId());
        assertTrue(result.addedToLibrary());
        verify(catalogRepository).addToUserLibrary("user-1", RECORDING_ID, NOW, "RECOGNITION");
        verify(eventWriter).writeAddedToLibrary(eq("user-1"), any(), eq(CANDIDATE_ID), eq(RECORDING_ID));
        verify(catalogRepository, never()).insertWork(any());
        verify(catalogRepository, never()).insertRecording(any());
        verify(catalogRepository, never()).insertRelease(any());
        verify(catalogRepository, never()).insertReleaseTrack(any());
    }

    @Test
    void reusesExistingRecordingMatchedByMbid() {
        givenTask(RecognitionTaskStatus.SUCCEEDED, NOW.plusSeconds(86_400));
        givenCandidate(null, Map.of("MBID", "mb-1"));
        when(catalogRepository.findRecordingIdByExternalId("MBID", "mb-1"))
                .thenReturn(Optional.of(RECORDING_ID));
        when(catalogRepository.isInUserLibrary("user-1", RECORDING_ID)).thenReturn(false);
        when(eventWriter.writeConfirmed(eq("user-1"), any(), eq(CANDIDATE_ID), eq(RECORDING_ID))).thenReturn(NOW);

        RecognitionConfirmResult result = service.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, false));

        assertEquals(RECORDING_ID, result.recordingId());
        verify(catalogRepository, never()).insertWork(any());
        verify(catalogRepository, never()).insertRecording(any());
        // 复用既有 Recording 时不追加占位发行，避免把本次候选的专辑名挂到别人的录音上
        verify(catalogRepository, never()).insertRelease(any());
        verify(catalogRepository, never()).insertReleaseTrack(any());
        verify(recognitionRepository).linkCandidateRecording(CANDIDATE_ID, RECORDING_ID);
    }

    @Test
    void alreadyLinkedCandidateReturnsSameRecordingWithoutCreating() {
        givenTask(RecognitionTaskStatus.SUCCEEDED, NOW.plusSeconds(86_400));
        givenCandidate(RECORDING_ID, Map.of("MBID", "mb-1"));
        when(catalogRepository.isInUserLibrary("user-1", RECORDING_ID)).thenReturn(false);
        when(eventWriter.writeConfirmed(eq("user-1"), any(), eq(CANDIDATE_ID), eq(RECORDING_ID))).thenReturn(NOW);

        RecognitionConfirmResult first = service.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, false));
        RecognitionConfirmResult second = service.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, false));

        assertEquals(RECORDING_ID, first.recordingId());
        assertEquals(first.recordingId(), second.recordingId());
        verify(catalogRepository, never()).insertWork(any());
        verify(catalogRepository, never()).insertRecording(any());
        verify(catalogRepository, never()).insertRelease(any());
        verify(catalogRepository, never()).insertReleaseTrack(any());
        verify(catalogRepository, never()).findRecordingIdByExternalId(anyString(), anyString());
        verify(recognitionRepository, never()).linkCandidateRecording(anyString(), anyString());
    }

    @Test
    void otherUsersTaskReturns404() {
        when(recognitionRepository.findByIdAndUserId(TASK_ID, "user-1")).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> service.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, false)));
    }

    @Test
    void expiredTaskReturns404() {
        givenTask(RecognitionTaskStatus.SUCCEEDED, NOW.minusSeconds(1));

        assertThrows(ResourceNotFoundException.class, () -> service.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, false)));
    }

    @Test
    void nonSucceededTaskReturns409() {
        givenTask(RecognitionTaskStatus.PENDING, NOW.plusSeconds(86_400));

        RecognitionApiException error = assertThrows(RecognitionApiException.class,
                () -> service.confirm("user-1", TASK_ID,
                        new RecognitionConfirmCommand(CANDIDATE_ID, false)));

        assertEquals(409, error.status().value());
        assertEquals("CONFLICT", error.code());
    }

    @Test
    void candidateFromAnotherTaskReturns404() {
        givenTask(RecognitionTaskStatus.SUCCEEDED, NOW.plusSeconds(86_400));
        when(recognitionRepository.findCandidateForUpdate(CANDIDATE_ID, TASK_ID)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> service.confirm("user-1", TASK_ID,
                new RecognitionConfirmCommand(CANDIDATE_ID, false)));
    }

    @Test
    void malformedIdsReturn400() {
        RecognitionApiException badTask = assertThrows(RecognitionApiException.class,
                () -> service.confirm("user-1", "not-a-uuid",
                        new RecognitionConfirmCommand(CANDIDATE_ID, false)));
        assertEquals("VALIDATION_FAILED", badTask.code());

        RecognitionApiException badCandidate = assertThrows(RecognitionApiException.class,
                () -> service.confirm("user-1", TASK_ID,
                        new RecognitionConfirmCommand("bad", false)));
        assertEquals("VALIDATION_FAILED", badCandidate.code());
    }

    // ---------------------------------------------------------------- Mock 结果入库防护

    @Test
    void mockProviderTaskIsRejectedWith403AndWritesNothing() {
        givenTask(RecognitionTaskStatus.SUCCEEDED, NOW.plusSeconds(86_400), "mock-recognition");

        RecognitionApiException error = assertThrows(RecognitionApiException.class,
                () -> service.confirm("user-1", TASK_ID,
                        new RecognitionConfirmCommand(CANDIDATE_ID, true)));

        assertEquals(403, error.status().value());
        assertEquals("MOCK_RESULT_NOT_CONFIRMABLE", error.code());
        assertFalse(error.retryAfter());
        assertNoWrites();
    }

    @Test
    void repeatedMockConfirmKeepsRejectingAndNeverWrites() {
        givenTask(RecognitionTaskStatus.SUCCEEDED, NOW.plusSeconds(86_400), "mock-recognition");

        for (int attempt = 0; attempt < 2; attempt++) {
            RecognitionApiException error = assertThrows(RecognitionApiException.class,
                    () -> service.confirm("user-1", TASK_ID,
                            new RecognitionConfirmCommand(CANDIDATE_ID, true)));
            assertEquals("MOCK_RESULT_NOT_CONFIRMABLE", error.code());
        }
        assertNoWrites();
    }

    @Test
    void mockPrefixCheckIsCaseInsensitiveSoNoVariantBypassesGuard() {
        givenTask(RecognitionTaskStatus.SUCCEEDED, NOW.plusSeconds(86_400), "MOCK-Metadata");

        RecognitionApiException error = assertThrows(RecognitionApiException.class,
                () -> service.confirm("user-1", TASK_ID,
                        new RecognitionConfirmCommand(CANDIDATE_ID, false)));

        assertEquals("MOCK_RESULT_NOT_CONFIRMABLE", error.code());
        assertNoWrites();
    }

    @Test
    void mockTaskThatIsNotSucceededStillReturnsConflictInsteadOf403() {
        givenTask(RecognitionTaskStatus.PENDING, NOW.plusSeconds(86_400), "mock-recognition");

        RecognitionApiException error = assertThrows(RecognitionApiException.class,
                () -> service.confirm("user-1", TASK_ID,
                        new RecognitionConfirmCommand(CANDIDATE_ID, false)));

        // 既有状态语义优先：非 SUCCEEDED 一律 409，避免暴露 Mock 判定细节
        assertEquals(409, error.status().value());
        assertEquals("CONFLICT", error.code());
        assertNoWrites();
    }

    private void assertNoWrites() {
        verify(catalogRepository, never()).insertWork(any());
        verify(catalogRepository, never()).insertRecording(any());
        verify(catalogRepository, never()).insertRelease(any());
        verify(catalogRepository, never()).insertReleaseTrack(any());
        verify(catalogRepository, never()).insertExternalRef(any());
        verify(catalogRepository, never()).addToUserLibrary(any(), any(), any(), any());
        verify(eventWriter, never()).writeConfirmed(any(), any(), any(), any());
        verify(eventWriter, never()).writeAddedToLibrary(any(), any(), any(), any());
        verify(recognitionRepository, never()).linkCandidateRecording(anyString(), anyString());
        verify(recognitionRepository, never()).findCandidateForUpdate(anyString(), anyString());
    }

    private void givenTask(RecognitionTaskStatus status, Instant expiresAt) {
        givenTask(status, expiresAt, REAL_PROVIDER_ID);
    }

    /**
     * @param providerId 任务上的 Provider 标识。{@link #REAL_PROVIDER_ID} 只是字符串标记，
     *                   用来代表“非 Mock Provider 的任务”，本测试不调用任何真实 Provider。
     */
    private void givenTask(RecognitionTaskStatus status, Instant expiresAt, String providerId) {
        when(recognitionRepository.findByIdAndUserId(TASK_ID, "user-1"))
                .thenReturn(Optional.of(new RecognitionTaskRecord(TASK_ID, "user-1",
                        RecognitionInputType.AUDIO_FINGERPRINT, null, null, "f".repeat(64), "dedupe", null,
                        status, providerId, 1, null, null, 1, 0, "trace", NOW, NOW, NOW, expiresAt)));
    }

    private void givenCandidate(String recordingId, Map<String, String> externalIds) {
        givenCandidate(recordingId, externalIds, "叶惠美", null);
    }

    private void givenCandidate(String recordingId, Map<String, String> externalIds,
                                String album, LocalDate releaseHint) {
        when(recognitionRepository.findCandidateForUpdate(CANDIDATE_ID, TASK_ID))
                .thenReturn(Optional.of(new RecognitionCandidateRecord(CANDIDATE_ID, TASK_ID, 0,
                        "晴天", List.of("周杰伦"), album, 269_000, releaseHint,
                        new BigDecimal("0.920"), externalIds, recordingId, NOW)));
    }
}
