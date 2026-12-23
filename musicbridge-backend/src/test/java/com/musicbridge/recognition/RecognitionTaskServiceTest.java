package com.musicbridge.recognition;

import com.musicbridge.clips.ClipRecord;
import com.musicbridge.clips.ClipRepository;
import com.musicbridge.clips.ClipStatus;
import com.musicbridge.provider.cache.CacheKeys;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.security.AccessForbiddenException;
import com.musicbridge.security.ConsentService;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.security.UploadConsentRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 提交与查询服务：校验、幂等三口径、能力预检、跨用户隔离与队列准入。
 */
class RecognitionTaskServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    private static final String USER = "user-1";
    private static final String CLIP_ID = "11111111-1111-1111-1111-111111111111";
    private static final String CONSENT_ID = "22222222-2222-2222-2222-222222222222";
    private static final String OTHER_CONSENT_ID = "33333333-3333-3333-3333-333333333333";
    private static final String FINGERPRINT = "AQAAAAbase64fingerprint0123";

    private InMemoryRecognitionRepository repository;
    private ClipRepository clipRepository;
    private ConsentService consentService;
    private ProviderManager providerManager;
    private RecognitionQueue queue;
    private RecognitionTaskService service;

    @BeforeEach
    void setUp() {
        repository = new InMemoryRecognitionRepository();
        clipRepository = mock(ClipRepository.class);
        consentService = mock(ConsentService.class);
        providerManager = mock(ProviderManager.class);
        queue = mock(RecognitionQueue.class);
        service = new RecognitionTaskService(repository, clipRepository, consentService, providerManager,
                new RecognitionProperties(), queue, new FingerprintVault(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(providerManager.hasAvailableRecognitionProvider(any())).thenReturn(true);
        when(clipRepository.findByIdAndUserId(CLIP_ID, USER)).thenReturn(Optional.of(clip()));
        when(consentService.requireActive(USER, CONSENT_ID)).thenReturn(consent(CONSENT_ID, "RAW_AUDIO"));
    }

    @Test
    void createsPendingTaskForFingerprintWithoutPersistingPlaintext() {
        RecognitionSubmitResult result = service.submit(USER, fingerprintCommand());

        assertFalse(result.deduplicated());
        RecognitionTaskRecord task = repository.tasks.get(result.task().id());
        assertEquals(RecognitionTaskStatus.PENDING, task.status());
        assertEquals(RecognitionInputType.AUDIO_FINGERPRINT, task.inputType());
        assertEquals(64, task.dedupeKey().length());
        assertEquals(64, task.fingerprintSha256().length());
        assertNotEquals(FINGERPRINT, task.fingerprintSha256());
        assertTrue(task.expiresAt().isAfter(NOW));
        verify(queue).reserve();
        verify(queue).dispatch(task.id());
    }

    @Test
    void rawAudioRequiresClipOwnershipAndMatchingConsent() {
        when(clipRepository.findByIdAndUserId(CLIP_ID, USER)).thenReturn(Optional.of(clip()));
        when(consentService.requireActive(USER, CONSENT_ID)).thenReturn(consent(CONSENT_ID, "RAW_AUDIO"));

        RecognitionSubmitResult result = service.submit(USER, rawAudioCommand());

        assertFalse(result.deduplicated());
        assertEquals(CLIP_ID, repository.tasks.get(result.task().id()).clipId());
        assertEquals(64, repository.tasks.get(result.task().id()).dedupeKey().length());
    }

    @Test
    void captureLoopbackConsentIsAcceptedForRawAudio() {
        // 系统音频采集的授权 scope 与文件上传同权，仅来源可区分
        when(clipRepository.findByIdAndUserId(CLIP_ID, USER)).thenReturn(Optional.of(clip()));
        when(consentService.requireActive(USER, CONSENT_ID))
                .thenReturn(consent(CONSENT_ID, "CAPTURE_LOOPBACK"));

        RecognitionSubmitResult result = service.submit(USER, rawAudioCommand());

        assertFalse(result.deduplicated());
        assertEquals(CLIP_ID, repository.tasks.get(result.task().id()).clipId());
    }

    @Test
    void crossUserClipIsNotFoundAndNoTaskIsCreated() {
        when(clipRepository.findByIdAndUserId(CLIP_ID, USER)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> service.submit(USER, rawAudioCommand()));
        assertTrue(repository.tasks.isEmpty());
        verify(queue, never()).reserve();
    }

    @Test
    void consentScopeMismatchIsForbidden() {
        when(clipRepository.findByIdAndUserId(CLIP_ID, USER)).thenReturn(Optional.of(clip()));
        when(consentService.requireActive(USER, CONSENT_ID)).thenReturn(consent(CONSENT_ID, "METADATA"));

        assertThrows(AccessForbiddenException.class, () -> service.submit(USER, rawAudioCommand()));
        assertTrue(repository.tasks.isEmpty());
    }

    @Test
    void consentNotMatchingClipIsForbidden() {
        when(clipRepository.findByIdAndUserId(CLIP_ID, USER)).thenReturn(Optional.of(clip()));
        when(consentService.requireActive(USER, CONSENT_ID)).thenReturn(consent(OTHER_CONSENT_ID, "RAW_AUDIO"));

        assertThrows(AccessForbiddenException.class, () -> service.submit(USER, rawAudioCommand()));
    }

    @Test
    void invalidInputTypeIsRejected() {
        RecognitionApiException error = assertThrows(RecognitionApiException.class,
                () -> service.submit(USER, new RecognitionSubmitCommand("NOT_A_TYPE", null, null,
                        FINGERPRINT, 10, null)));
        assertEquals(400, error.status().value());
        assertEquals("INVALID_INPUT", error.code());
    }

    @Test
    void rawAudioMustNotCarryFingerprintFields() {
        RecognitionApiException error = assertThrows(RecognitionApiException.class,
                () -> service.submit(USER, new RecognitionSubmitCommand("RAW_AUDIO", CLIP_ID, CONSENT_ID,
                        FINGERPRINT, 10, null)));
        assertEquals("INVALID_INPUT", error.code());
    }

    @Test
    void fingerprintPathMustNotCarryClipFields() {
        RecognitionApiException error = assertThrows(RecognitionApiException.class,
                () -> service.submit(USER, new RecognitionSubmitCommand("AUDIO_FINGERPRINT", CLIP_ID,
                        CONSENT_ID, FINGERPRINT, 10, null)));
        assertEquals("INVALID_INPUT", error.code());
    }

    @Test
    void fingerprintFormatAndDurationAreValidated() {
        assertThrows(RecognitionApiException.class, () -> service.submit(USER,
                new RecognitionSubmitCommand("AUDIO_FINGERPRINT", null, null, "short", 10, null)));
        assertThrows(RecognitionApiException.class, () -> service.submit(USER,
                new RecognitionSubmitCommand("AUDIO_FINGERPRINT", null, null, FINGERPRINT, 0, null)));
        assertThrows(RecognitionApiException.class, () -> service.submit(USER,
                new RecognitionSubmitCommand("AUDIO_FINGERPRINT", null, null, FINGERPRINT, 301, null)));
    }

    @Test
    void providerUnavailableReturns503AndCreatesNoTask() {
        when(providerManager.hasAvailableRecognitionProvider(RecognitionInputType.AUDIO_FINGERPRINT))
                .thenReturn(false);

        RecognitionApiException error = assertThrows(RecognitionApiException.class,
                () -> service.submit(USER, fingerprintCommand()));
        assertEquals(503, error.status().value());
        assertEquals("PROVIDER_UNAVAILABLE", error.code());
        assertTrue(repository.tasks.isEmpty());
        verify(queue, never()).reserve();
    }

    @Test
    void activeTaskIsDeduplicatedWith200() {
        String dedupeKey = CacheKeys.sha256("AUDIO_FINGERPRINT|" + CacheKeys.sha256(FINGERPRINT));
        seed("task-active", dedupeKey, RecognitionTaskStatus.RUNNING, NOW.minusSeconds(5), NOW.plusSeconds(3600));

        RecognitionSubmitResult result = service.submit(USER, fingerprintCommand());

        assertTrue(result.deduplicated());
        assertEquals("task-active", result.task().id());
        assertEquals(1, repository.tasks.size());
        verify(queue, never()).reserve();
    }

    @Test
    void succeededWithinRetentionIsDeduplicatedWithoutProviderCall() {
        seed("task-done", rawDedupeKey(), RecognitionTaskStatus.SUCCEEDED, NOW.minusSeconds(3600),
                NOW.plusSeconds(3600));

        RecognitionSubmitResult result = service.submit(USER, rawAudioCommand());

        assertTrue(result.deduplicated());
        assertEquals("task-done", result.task().id());
        verify(providerManager, never()).hasAvailableRecognitionProvider(any());
    }

    @Test
    void noMatchIsReusedWithinWindowButAllowsNewAfterwards() {
        seed("task-nomatch", rawDedupeKey(), RecognitionTaskStatus.NO_MATCH, NOW.minusSeconds(60),
                NOW.plusSeconds(3600));
        assertTrue(service.submit(USER, rawAudioCommand()).deduplicated());

        repository.tasks.clear();
        seed("task-old", rawDedupeKey(), RecognitionTaskStatus.NO_MATCH, NOW.minusSeconds(11 * 60),
                NOW.plusSeconds(3600));
        RecognitionSubmitResult result = service.submit(USER, rawAudioCommand());
        assertFalse(result.deduplicated());
        assertEquals(2, repository.tasks.size());
    }

    @Test
    void failedTaskDoesNotBlockNewSubmission() {
        seed("task-failed", rawDedupeKey(), RecognitionTaskStatus.FAILED, NOW.minusSeconds(60),
                NOW.plusSeconds(3600));

        RecognitionSubmitResult result = service.submit(USER, rawAudioCommand());

        assertFalse(result.deduplicated());
        assertEquals(2, repository.tasks.size());
    }

    @Test
    void tooManyActiveTasksReturns429() {
        seed("task-a", "key-a", RecognitionTaskStatus.PENDING, NOW, NOW.plusSeconds(3600));
        seed("task-b", "key-b", RecognitionTaskStatus.RUNNING, NOW, NOW.plusSeconds(3600));
        when(clipRepository.findByIdAndUserId(CLIP_ID, USER)).thenReturn(Optional.of(clip()));
        when(consentService.requireActive(USER, CONSENT_ID)).thenReturn(consent(CONSENT_ID, "RAW_AUDIO"));

        RecognitionApiException error = assertThrows(RecognitionApiException.class,
                () -> service.submit(USER, rawAudioCommand()));
        assertEquals(429, error.status().value());
        assertEquals("TOO_MANY_ACTIVE_TASKS", error.code());
    }

    @Test
    void queueFullReturns429() {
        when(clipRepository.findByIdAndUserId(CLIP_ID, USER)).thenReturn(Optional.of(clip()));
        when(consentService.requireActive(USER, CONSENT_ID)).thenReturn(consent(CONSENT_ID, "RAW_AUDIO"));
        doThrow(RecognitionApiException.queueFull()).when(queue).reserve();

        RecognitionApiException error = assertThrows(RecognitionApiException.class,
                () -> service.submit(USER, rawAudioCommand()));
        assertEquals(429, error.status().value());
        assertEquals("QUEUE_FULL", error.code());
        assertTrue(repository.tasks.isEmpty());
    }

    @Test
    void getReturnsExpiredTaskAsNotFound() {
        String taskId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
        seed(taskId, rawDedupeKey(), RecognitionTaskStatus.SUCCEEDED, NOW.minusSeconds(86_400),
                NOW.minusSeconds(1));

        ResourceNotFoundException error = assertThrows(ResourceNotFoundException.class,
                () -> service.get(USER, taskId));
        assertTrue(error.getMessage().contains("过期"));
    }

    @Test
    void getHidesOtherUsersTask() {
        String taskId = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
        seed(taskId, rawDedupeKey(), RecognitionTaskStatus.SUCCEEDED, NOW.minusSeconds(60),
                NOW.plusSeconds(3600));

        assertThrows(ResourceNotFoundException.class, () -> service.get("user-2", taskId));
    }

    @Test
    void getRejectsMalformedRecognitionId() {
        RecognitionApiException error = assertThrows(RecognitionApiException.class,
                () -> service.get(USER, "not-a-uuid"));
        assertEquals("VALIDATION_FAILED", error.code());
    }

    @Test
    void missingRecognitionConfigReturnsExplicitConfigError() {
        when(providerManager.hasAvailableRecognitionProvider(RecognitionInputType.AUDIO_FINGERPRINT))
                .thenReturn(false);
        when(providerManager.recognitionUnavailableCode(RecognitionInputType.AUDIO_FINGERPRINT))
                .thenReturn("PROVIDER_CONFIG_ERROR");

        RecognitionApiException error = assertThrows(RecognitionApiException.class,
                () -> service.submit(USER, fingerprintCommand()));

        assertEquals(503, error.status().value());
        assertEquals("PROVIDER_CONFIG_ERROR", error.code());
        assertTrue(error.getMessage().contains("尚未配置音乐识别服务"));
        assertTrue(repository.tasks.isEmpty());
        verify(queue, never()).reserve();
    }

    // ---------------------------------------------------------------- 辅助

    private RecognitionSubmitCommand fingerprintCommand() {
        return new RecognitionSubmitCommand("AUDIO_FINGERPRINT", null, null, FINGERPRINT, 10, null);
    }

    private RecognitionSubmitCommand rawAudioCommand() {
        return new RecognitionSubmitCommand("RAW_AUDIO", CLIP_ID, CONSENT_ID, null, null, null);
    }

    private String rawDedupeKey() {
        return CacheKeys.sha256("RAW_AUDIO|" + CLIP_ID);
    }

    private void seed(String id, String dedupeKey, RecognitionTaskStatus status, Instant requestedAt,
                      Instant expiresAt) {
        repository.tasks.put(id, new RecognitionTaskRecord(id, USER, RecognitionInputType.RAW_AUDIO,
                CLIP_ID, CONSENT_ID, null, dedupeKey, null, status, null, 0, null, null, 0, 0,
                "trace-" + id, requestedAt, requestedAt, status.isTerminal() ? requestedAt : null, expiresAt));
    }

    private ClipRecord clip() {
        return new ClipRecord(CLIP_ID, USER, CONSENT_ID, "WAV", "audio/wav", 8_000, 1_000,
                "a.wav", CLIP_ID + ".wav", ClipStatus.STORED, NOW.minusSeconds(60), NOW.plusSeconds(1_800));
    }

    private UploadConsentRecord consent(String id, String scope) {
        return new UploadConsentRecord(id, USER, scope, "recognition", NOW.minusSeconds(60),
                null, null, 30);
    }
}
