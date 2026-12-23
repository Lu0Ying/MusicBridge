package com.musicbridge.recognition;

import com.musicbridge.clips.ClipRecord;
import com.musicbridge.clips.ClipRepository;
import com.musicbridge.clips.ClipStatus;
import com.musicbridge.common.RequestContext;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.manager.ProviderBudgetExhaustedException;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.recognition.RecognitionCandidate;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.provider.recognition.RecognitionResult;
import com.musicbridge.security.AccessForbiddenException;
import com.musicbridge.security.ConsentService;
import com.musicbridge.security.UploadConsentRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Worker：状态流转、错误码映射、NO_MATCH 语义、超时与预算配置。
 */
class RecognitionWorkerTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    private static final String USER = "user-1";
    private static final String CLIP_ID = "11111111-1111-1111-1111-111111111111";
    private static final String CONSENT_ID = "22222222-2222-2222-2222-222222222222";

    private InMemoryRecognitionRepository repository;
    private ClipRepository clipRepository;
    private ConsentService consentService;
    private ProviderManager providerManager;
    private MusicEventWriter eventWriter;
    private RecognitionHistoryService historyService;
    private FingerprintVault vault;
    private RecognitionProperties properties;
    private ProviderProperties providerProperties;
    private ExecutorService callExecutor;
    private RecognitionWorker worker;

    @BeforeEach
    void setUp() {
        repository = new InMemoryRecognitionRepository();
        clipRepository = mock(ClipRepository.class);
        consentService = mock(ConsentService.class);
        providerManager = mock(ProviderManager.class);
        eventWriter = mock(MusicEventWriter.class);
        historyService = mock(RecognitionHistoryService.class);
        vault = new FingerprintVault();
        properties = new RecognitionProperties();
        properties.setTaskTimeoutMs(2_000);
        providerProperties = new ProviderProperties();
        callExecutor = Executors.newVirtualThreadPerTaskExecutor();
        worker = new RecognitionWorker(repository, clipRepository, consentService, providerManager,
                providerProperties, properties, vault, eventWriter, historyService, callExecutor,
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(providerManager.hasAvailableRecognitionProvider(any())).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        callExecutor.close();
    }

    @Test
    void successfulRecognitionPersistsCandidatesAndWritesEvent() {
        seedRawAudioTask("task-1");
        when(providerManager.recognize(any(), any())).thenReturn(resultWithCandidate());

        worker.process("task-1");

        RecognitionTaskRecord task = repository.tasks.get("task-1");
        assertEquals(RecognitionTaskStatus.SUCCEEDED, task.status());
        assertEquals("mock-recognition", task.providerId());
        assertEquals(1, task.candidateCount());
        assertEquals(1, repository.findCandidates("task-1").size());
        verify(eventWriter).writeRecognized(any(), eq("mock-recognition"), anyList());
    }

    @Test
    void noMatchIsTerminalButNotAnError() {
        seedRawAudioTask("task-1");
        when(providerManager.recognize(any(), any()))
                .thenThrow(ProviderException.noMatch("mock-recognition", "empty"));

        worker.process("task-1");

        RecognitionTaskRecord task = repository.tasks.get("task-1");
        assertEquals(RecognitionTaskStatus.NO_MATCH, task.status());
        assertNull(task.errorCode());
        verify(eventWriter, never()).writeRecognized(any(), any(), anyList());
    }

    @Test
    void providerFailureMapsToTaskErrorAndDoesNotEscape() {
        seedRawAudioTask("task-1");
        when(providerManager.recognize(any(), any()))
                .thenThrow(ProviderException.rateLimited("mock-recognition", "slow down", Duration.ofSeconds(1)));

        assertDoesNotThrow(() -> worker.process("task-1"));

        RecognitionTaskRecord task = repository.tasks.get("task-1");
        assertEquals(RecognitionTaskStatus.FAILED, task.status());
        assertEquals("PROVIDER_RATE_LIMITED", task.errorCode());
    }

    @Test
    void providerTimeoutMapsToTerminalProviderUnavailableAndDoesNotEscape() {
        seedRawAudioTask("task-1");
        when(providerManager.recognize(any(), any()))
                .thenThrow(ProviderException.temporary("audd", "调用超时: 50ms",
                        new java.util.concurrent.TimeoutException("timeout")));

        assertDoesNotThrow(() -> worker.process("task-1"));

        RecognitionTaskRecord task = repository.tasks.get("task-1");
        assertEquals(RecognitionTaskStatus.FAILED, task.status(), "超时后任务必须落终态，不能停在 PENDING/RUNNING");
        assertEquals("PROVIDER_UNAVAILABLE", task.errorCode(), "Provider 超时归为临时不可用，与任务级 TIMEOUT 区分");
        assertEquals("Provider 调用失败: TEMPORARY_UNAVAILABLE", task.errorMessage());
    }

    @Test
    void budgetExhaustionBecomesBudgetExceeded() {
        seedRawAudioTask("task-1");
        when(providerManager.recognize(any(), any()))
                .thenThrow(new ProviderBudgetExhaustedException("budget"));

        worker.process("task-1");

        assertEquals("BUDGET_EXCEEDED", repository.tasks.get("task-1").errorCode());
        assertEquals(RecognitionTaskStatus.FAILED, repository.tasks.get("task-1").status());
    }

    @Test
    void taskTimeoutProducesTimeoutTerminalState() {
        properties.setTaskTimeoutMs(50);
        seedRawAudioTask("task-1");
        when(providerManager.recognize(any(), any())).thenAnswer(invocation -> {
            Thread.sleep(1_000);
            return resultWithCandidate();
        });

        worker.process("task-1");

        RecognitionTaskRecord task = repository.tasks.get("task-1");
        assertEquals(RecognitionTaskStatus.FAILED, task.status());
        assertEquals("TIMEOUT", task.errorCode());
    }

    @Test
    void revokedConsentCancelsBeforeCallingProvider() {
        seedRawAudioTask("task-1");
        when(clipRepository.findByIdAndUserId(CLIP_ID, USER)).thenReturn(Optional.of(clip(ClipStatus.STORED)));
        when(consentService.requireActive(USER, CONSENT_ID))
                .thenThrow(new AccessForbiddenException("授权已撤销"));

        worker.process("task-1");

        RecognitionTaskRecord task = repository.tasks.get("task-1");
        assertEquals(RecognitionTaskStatus.CANCELLED, task.status());
        assertEquals("CONSENT_REVOKED", task.errorCode());
        verify(providerManager, never()).recognize(any(), any());
    }

    @Test
    void expiredClipCancelsTask() {
        seedRawAudioTask("task-1");
        when(clipRepository.findByIdAndUserId(CLIP_ID, USER))
                .thenReturn(Optional.of(clip(ClipStatus.EXPIRED)));

        worker.process("task-1");

        assertEquals(RecognitionTaskStatus.CANCELLED, repository.tasks.get("task-1").status());
        assertEquals("CLIP_EXPIRED", repository.tasks.get("task-1").errorCode());
    }

    @Test
    void fingerprintTaskWithoutVaultPayloadIsCancelledOnRestart() {
        seedFingerprintTask("task-fp");
        // 不在 vault 放指纹：模拟进程重启后原文丢失

        worker.process("task-fp");

        RecognitionTaskRecord task = repository.tasks.get("task-fp");
        assertEquals(RecognitionTaskStatus.CANCELLED, task.status());
        assertEquals("INTERRUPTED_RESTART", task.errorCode());
    }

    @Test
    void noProviderAtExecutionTimeFailsTaskNotHttp() {
        seedRawAudioTask("task-1");
        when(providerManager.hasAvailableRecognitionProvider(any())).thenReturn(false);

        assertDoesNotThrow(() -> worker.process("task-1"));

        assertEquals("PROVIDER_UNAVAILABLE", repository.tasks.get("task-1").errorCode());
        assertEquals(RecognitionTaskStatus.FAILED, repository.tasks.get("task-1").status());
    }

    @Test
    void budgetComesFromProviderPolicyConfiguration() {
        providerProperties.getPolicy().setMaxExternalCallsPerTask(2);
        providerProperties.getPolicy().setMaxSwitchesPerTask(1);
        seedRawAudioTask("task-1");
        stubRawAudioAccess();
        AtomicReference<RequestContext> captured = new AtomicReference<>();
        when(providerManager.recognize(any(), any())).thenAnswer(invocation -> {
            captured.set(invocation.getArgument(1));
            return resultWithCandidate();
        });

        worker.process("task-1");

        assertEquals(2, captured.get().budget().maxCalls());
        assertEquals(1, captured.get().budget().maxSwitches());
    }

    @Test
    void defaultBudgetMatchesContractFiveAndTwo() {
        seedRawAudioTask("task-1");
        stubRawAudioAccess();
        AtomicReference<RequestContext> captured = new AtomicReference<>();
        when(providerManager.recognize(any(), any())).thenAnswer(invocation -> {
            captured.set(invocation.getArgument(1));
            return resultWithCandidate();
        });

        worker.process("task-1");

        assertEquals(5, captured.get().budget().maxCalls());
        assertEquals(2, captured.get().budget().maxSwitches());
    }

    // ---------------------------------------------------------------- 辅助

    private void stubRawAudioAccess() {
        when(clipRepository.findByIdAndUserId(CLIP_ID, USER)).thenReturn(Optional.of(clip(ClipStatus.STORED)));
        when(consentService.requireActive(USER, CONSENT_ID))
                .thenReturn(new UploadConsentRecord(CONSENT_ID, USER, "RAW_AUDIO", "recognition",
                        NOW.minusSeconds(60), null, null, 30));
    }

    private void seedRawAudioTask(String id) {
        stubRawAudioAccess();
        repository.tasks.put(id, new RecognitionTaskRecord(id, USER, RecognitionInputType.RAW_AUDIO,
                CLIP_ID, CONSENT_ID, null, "dedupe-" + id, null, RecognitionTaskStatus.PENDING, null, 0,
                null, null, 0, 0, "trace-" + id, NOW, null, null, NOW.plusSeconds(3_600)));
    }

    private void seedFingerprintTask(String id) {
        repository.tasks.put(id, new RecognitionTaskRecord(id, USER, RecognitionInputType.AUDIO_FINGERPRINT,
                null, null, "f".repeat(64), "dedupe-" + id, null, RecognitionTaskStatus.PENDING, null, 0,
                null, null, 0, 0, "trace-" + id, NOW, null, null, NOW.plusSeconds(3_600)));
    }

    private ClipRecord clip(ClipStatus status) {
        return new ClipRecord(CLIP_ID, USER, CONSENT_ID, "WAV", "audio/wav", 8_000, 1_000,
                "a.wav", CLIP_ID + ".wav", status, NOW.minusSeconds(60), NOW.plusSeconds(1_800));
    }

    private RecognitionResult resultWithCandidate() {
        RecognitionCandidate candidate = new RecognitionCandidate("晴天", List.of("周杰伦"), "叶惠美",
                Duration.ofSeconds(269), LocalDate.of(2003, 7, 31), 0.92,
                Map.of("MBID", "m1"), "debug");
        return new RecognitionResult(List.of(candidate), "mock-recognition", NOW);
    }
}
