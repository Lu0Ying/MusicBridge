package com.musicbridge.recognition;

import com.musicbridge.catalog.CatalogRepository;
import com.musicbridge.catalog.ExternalRefRecord;
import com.musicbridge.clips.ClipRecord;
import com.musicbridge.clips.ClipRepository;
import com.musicbridge.clips.ClipStatus;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.media.CoverService;
import com.musicbridge.metadata.enrich.CandidateEnrichment;
import com.musicbridge.metadata.fusion.MetadataFusionService;
import com.musicbridge.provider.audd.AuddApiResponse;
import com.musicbridge.provider.audd.AuddRecognitionProvider;
import com.musicbridge.provider.acrcloud.AcrCloudApiClient;
import com.musicbridge.provider.acrcloud.AcrCloudTestSupport;
import com.musicbridge.provider.acrcloud.AcrCloudApiResponse;
import com.musicbridge.provider.acrcloud.AcrCloudRecognitionProvider;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.manager.MetadataLookup;
import com.musicbridge.provider.manager.ProviderCallExecutor;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.manager.ProviderRuntimeState;
import com.musicbridge.provider.mock.MockRecognitionProvider;
import com.musicbridge.provider.observability.InMemoryProviderCallLogRecorder;
import com.musicbridge.provider.observability.ProviderCallLog;
import com.musicbridge.provider.recognition.RecognitionResult;
import com.musicbridge.security.ConsentService;
import com.musicbridge.security.UploadConsentRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.CLOCK;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.FAKE_AUDD_TOKEN;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.FAKE_KEY;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.FAKE_SECRET;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.defaultClipSource;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.enable;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.managerOf;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.rawRequest;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.taskContext;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AudD(100) → ACRCloud(110) 备用切换，以及 ACRCloud 候选进入现有 Worker → 补全 → 确认入库链路。
 * <p>全部使用虚构凭据与假客户端，不访问真实 AudD 或 ACRCloud；Mock Provider 用于验证不会被触发。</p>
 */
class AcrCloudRoutingPipelineTest {

    private static final Instant NOW = Instant.parse("2026-12-27T00:00:00Z");
    private static final String USER = "user-1";
    private static final String TASK_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String CLIP_ID = "11111111-1111-1111-1111-111111111111";
    private static final String CONSENT_ID = "22222222-2222-2222-2222-222222222222";
    private static final String ACR_SUCCESS = """
            {"status":{"code":0,"msg":"Success"},"metadata":{"music":[{
              "title":"晴天","artists":[{"name":"周杰伦"}],"album":{"name":"叶惠美"},
              "duration_ms":269000,"release_date":"2003-07-31","score":100,
              "acrid":"f34aa641057cd7ff2874212799cbd828","external_ids":{"isrc":["TWA120300001"]}
            }]}}
            """;

    private ProviderProperties properties;
    private ProviderRuntimeState runtimeState;
    private InMemoryProviderCallLogRecorder recorder;
    private ProviderCallExecutor callExecutor;
    private final int[] auddUploads = {0};
    private final int[] acrUploads = {0};
    private volatile AcrCloudApiResponse acrResponse = new AcrCloudApiResponse(200, ACR_SUCCESS, null);
    private volatile String auddResponse = "{\"status\":\"success\",\"result\":null}";
    private ProviderManager manager;
    private MockRecognitionProvider mockProvider;
    private MusicEventWriter eventWriter;
    private RecognitionHistoryService historyService;

    @BeforeEach
    void setUp() {
        properties = new ProviderProperties();
        ProviderProperties.ProviderSetting audd = enable(properties, "audd", 100, 0);
        audd.setApiKey(FAKE_AUDD_TOKEN);
        ProviderProperties.ProviderSetting acr = enable(properties, AcrCloudRecognitionProvider.PROVIDER_ID, 110, 0);
        acr.setApiKey(FAKE_KEY);
        acr.setAccessSecret(FAKE_SECRET);
        acr.setBaseUrl("identify-cn-north-1.acrcloud.cn");
        // 与 local/mvp 默认一致：Mock 默认关闭，确保断言的是真实 Provider 行为
        ProviderProperties.ProviderSetting mock = enable(properties,
                MockRecognitionProvider.PROVIDER_ID, 999, 0);
        mock.setEnabled(false);

        runtimeState = new ProviderRuntimeState();
        recorder = new InMemoryProviderCallLogRecorder();
        callExecutor = new ProviderCallExecutor();
        auddUploads[0] = 0;
        acrUploads[0] = 0;
        acrResponse = new AcrCloudApiResponse(200, ACR_SUCCESS, null);
        auddResponse = "{\"status\":\"success\",\"result\":null}";

        var auddProvider = new AuddRecognitionProvider(properties,
                (token, name, type, bytes) -> {
                    auddUploads[0]++;
                    return new AuddApiResponse(200, auddResponse, null);
                }, defaultClipSource(), new com.fasterxml.jackson.databind.ObjectMapper(), CLOCK);
        AcrCloudApiClient acrClient = (key, secret, name, type, bytes) -> {
            acrUploads[0]++;
            return acrResponse;
        };
        var acrProvider = AcrCloudTestSupport.provider(properties, acrClient, defaultClipSource());
        mockProvider = new MockRecognitionProvider();
        manager = managerOf(properties, runtimeState, recorder, callExecutor,
                List.of(auddProvider, acrProvider, mockProvider));
        eventWriter = mock(MusicEventWriter.class);
        historyService = mock(RecognitionHistoryService.class);
    }

    @AfterEach
    void tearDown() {
        callExecutor.shutdown();
    }

    @Test
    void auddHasPriorityAndAcrCloudIsNotCalledWhenAuddMatches() {
        auddResponse = """
                {"status":"success","result":{"title":"Yesterday","artist":"The Beatles","album":"Help!"}}
                """;

        RecognitionResult result = manager.recognize(rawRequest("clip-a"), taskContext("task-a"));

        assertEquals("audd", result.providerId());
        assertEquals(1, auddUploads[0]);
        assertEquals(0, acrUploads[0]);
        assertEquals(0, mockCalls());
    }

    @Test
    void auddNoMatchOrQuotaExceededSwitchesToAcrCloudWithoutMock() {
        auddResponse = "{\"status\":\"success\",\"result\":null}";
        RecognitionResult noMatchFallback = manager.recognize(rawRequest("clip-b"), taskContext("task-b"));
        assertEquals(AcrCloudRecognitionProvider.PROVIDER_ID, noMatchFallback.providerId());
        assertEquals("晴天", noMatchFallback.candidates().get(0).title());
        assertEquals(1, auddUploads[0]);
        assertEquals(1, acrUploads[0]);
        assertEquals(0, mockCalls());
        assertTrue(callLogs("task-b").stream().anyMatch(log -> "acrcloud".equals(log.toProvider())));

        auddResponse = "{\"status\":\"error\",\"error\":{\"error_code\":902,\"error_message\":\"quota\"}}";
        RecognitionResult quotaFallback = manager.recognize(rawRequest("clip-c"), taskContext("task-c"));
        assertEquals(AcrCloudRecognitionProvider.PROVIDER_ID, quotaFallback.providerId());
        assertEquals(2, auddUploads[0]);
        assertEquals(2, acrUploads[0]);
        assertEquals(0, mockCalls());
    }

    @Test
    void authErrorDoesNotSwitchAndBothUnavailableReturnClearError() {
        auddResponse = "{\"status\":\"error\",\"error\":{\"error_code\":900,\"error_message\":\"bad token\"}}";
        ProviderException auth = assertThrows(ProviderException.class,
                () -> manager.recognize(rawRequest("clip-d"), taskContext("task-d")));
        assertEquals(ProviderErrorCode.AUTH_INVALID, auth.errorCode());
        assertEquals(1, auddUploads[0]);
        assertEquals(0, acrUploads[0], "鉴权错误不得通过反复切换 Provider 掩盖");
        assertEquals(0, mockCalls());

        runtimeState.enableProvider("audd");
        // 与 local/mvp 默认配置一致：真实联调时不要启用 Mock
        properties.settingFor(MockRecognitionProvider.PROVIDER_ID).setEnabled(false);
        auddResponse = "{\"status\":\"error\",\"error\":{\"error_code\":902,\"error_message\":\"quota\"}}";
        acrResponse = new AcrCloudApiResponse(200, "{\"status\":{\"code\":3003,\"msg\":\"Limit exceeded\"}}", null);
        ProviderException bothFailed = assertThrows(ProviderException.class,
                () -> manager.recognize(rawRequest("clip-e"), taskContext("task-e")));
        assertEquals(ProviderErrorCode.QUOTA_EXCEEDED, bothFailed.errorCode());
        assertEquals(AcrCloudRecognitionProvider.PROVIDER_ID, bothFailed.providerId());
        assertEquals(1, acrUploads[0], "ACRCloud 配额错误不得自动重试");
        assertEquals(0, mockCalls());
        assertTrue(callLogs("task-e").stream().anyMatch(log ->
                AcrCloudRecognitionProvider.PROVIDER_ID.equals(log.provider())
                        && "3003".equals(log.providerErrorCode())));
    }

    @Test
    void acrCloudErrorsNeverTriggerMockCandidate() {
        auddResponse = "{\"status\":\"success\",\"result\":null}";
        acrResponse = new AcrCloudApiResponse(200, "{\"status\":{\"code\":3001,\"msg\":\"Invalid Access Key\"}}", null);
        ProviderException error = assertThrows(ProviderException.class,
                () -> manager.recognize(rawRequest("clip-f"), taskContext("task-f")));
        assertEquals(ProviderErrorCode.AUTH_INVALID, error.errorCode());
        assertEquals("3001", error.providerErrorCode());
        assertEquals(0, mockCalls());
        assertEquals(0, callLogs("task-f").stream()
                .filter(log -> !log.cacheHit() && MockRecognitionProvider.PROVIDER_ID.equals(log.provider()))
                .count());
    }

    @Test
    void acrCloudCandidateFlowsThroughWorkerEnrichmentAndConfirmationIntoLibrary() {
        auddResponse = "{\"status\":\"success\",\"result\":null}";
        InMemoryRecognitionRepository repository = new InMemoryRecognitionRepository();
        ClipRepository clipRepository = mock(ClipRepository.class);
        ConsentService consentService = mock(ConsentService.class);
        MusicEventWriter eventWriter = mock(MusicEventWriter.class);
        RecognitionHistoryService historyService = mock(RecognitionHistoryService.class);
        RecognitionProperties recognitionProperties = new RecognitionProperties();
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            when(clipRepository.findByIdAndUserId(CLIP_ID, USER))
                    .thenReturn(Optional.of(clip(ClipStatus.STORED)));
            when(consentService.requireActive(USER, CONSENT_ID))
                    .thenReturn(new UploadConsentRecord(CONSENT_ID, USER, "RAW_AUDIO", "recognition",
                            NOW.minusSeconds(60), null, null, 30));
            repository.tasks.put(TASK_ID, new RecognitionTaskRecord(TASK_ID, USER,
                    com.musicbridge.provider.recognition.RecognitionInputType.RAW_AUDIO,
                    CLIP_ID, CONSENT_ID, null, "dedupe-acr", null, RecognitionTaskStatus.PENDING,
                    null, 0, null, null, 0, 0, "trace-acr", NOW, null, null, NOW.plusSeconds(3600)));

            RecognitionWorker worker = new RecognitionWorker(repository, clipRepository, consentService,
                    manager, properties, recognitionProperties, new FingerprintVault(),
                    eventWriter, historyService, executor, Clock.fixed(NOW, ZoneOffset.UTC));
            worker.process(TASK_ID);

            RecognitionTaskRecord task = repository.tasks.get(TASK_ID);
            assertEquals(RecognitionTaskStatus.SUCCEEDED, task.status());
            assertEquals(AcrCloudRecognitionProvider.PROVIDER_ID, task.providerId());
            assertEquals(1, task.candidateCount());
            RecognitionCandidateRecord candidate = repository.findCandidates(TASK_ID).get(0);
            assertEquals("晴天", candidate.title());
            assertEquals(List.of("周杰伦"), candidate.artists());
            assertEquals("f34aa641057cd7ff2874212799cbd828",
                    candidate.externalIds().get("ACRCLOUD_ACRID"));
            assertEquals("TWA120300001", candidate.externalIds().get("ISRC"));

            // 资料补全：使用真实融合服务 + 假元数据 Provider，验证 ACRCloud 候选可被正常补全
            ProviderManager metadataManager = mock(ProviderManager.class);
            when(metadataManager.hasAvailableMetadataProvider()).thenReturn(true);
            when(metadataManager.lookupMetadataFrom(eq("musicbrainz"), any(), any()))
                    .thenThrow(ProviderException.noMatch("musicbrainz", "no result"));
            var itunesRecord = new com.musicbridge.provider.dto.MetadataRecord(null,
                    new com.musicbridge.provider.dto.RecordingDTO(null, "晴天", List.of("周杰伦"),
                            java.util.Map.of(), java.time.Duration.ofMillis(269000),
                            java.time.LocalDate.parse("2003-07-31"),
                            com.musicbridge.provider.dto.VersionType.ORIGINAL, null),
                    List.of(), List.of(), List.of(), null, null);
            when(metadataManager.lookupMetadataFrom(eq("itunes"), any(), any()))
                    .thenReturn(new MetadataLookup(itunesRecord, false));
            CoverService coverService = mock(CoverService.class);
            when(coverService.probe(any())).thenReturn(new CoverService.CoverProbe(false, null, null, "no cover"));
            CandidateEnrichService enrichService = new CandidateEnrichService(
                    new CandidateAccessService(repository, Clock.fixed(NOW, ZoneOffset.UTC)),
                    metadataManager, new MetadataFusionService(), coverService,
                    new EnrichRateGuard(Clock.fixed(NOW, ZoneOffset.UTC)),
                    Clock.fixed(NOW, ZoneOffset.UTC));
            CandidateEnrichment enrichment = enrichService.enrich(USER, TASK_ID, candidate.id());
            assertNotNull(enrichment);
            assertEquals("晴天", enrichment.metadata().title());

            // 确认入库：验证非 Mock 候选可加入用户曲库
            CatalogRepository catalogRepository = mock(CatalogRepository.class);
            when(catalogRepository.findRecordingIdByExternalId(anyString(), anyString()))
                    .thenReturn(Optional.empty());
            when(catalogRepository.isInUserLibrary(eq(USER), anyString())).thenReturn(true);
            when(eventWriter.writeConfirmed(eq(USER), any(), eq(candidate.id()), anyString()))
                    .thenReturn(NOW);
            RecognitionConfirmService confirmService = new RecognitionConfirmService(repository,
                    catalogRepository, eventWriter, historyService, Clock.fixed(NOW, ZoneOffset.UTC));
            var confirmResult = confirmService.confirm(USER, TASK_ID,
                    new RecognitionConfirmCommand(candidate.id(), true));
            assertTrue(confirmResult.addedToLibrary());
            verify(catalogRepository).addToUserLibrary(eq(USER), anyString(), eq(NOW), eq("RECOGNITION"));
            ArgumentCaptor<ExternalRefRecord> refs = ArgumentCaptor.forClass(ExternalRefRecord.class);
            verify(catalogRepository).insertExternalRef(refs.capture());
            assertEquals(AcrCloudRecognitionProvider.PROVIDER_ID, refs.getValue().sourceProvider());
            verify(historyService).linkRecording(eq(USER), eq(TASK_ID), eq(confirmResult.recordingId()));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void auddQuotaWithAcrCloudDisabledReportsDisabledBackupAndActualProvider() {
        properties.settingFor(AcrCloudRecognitionProvider.PROVIDER_ID).setEnabled(false);
        auddResponse = "{\"status\":\"error\",\"error\":{\"error_code\":902,\"error_message\":\"quota\"}}";

        InMemoryRecognitionRepository repository = runWorkerTask("task-disabled-backup");

        RecognitionTaskRecord task = repository.tasks.get("task-disabled-backup");
        assertEquals(RecognitionTaskStatus.FAILED, task.status());
        assertEquals("audd", task.providerId(), "失败任务的 provider_id 必须记录实际调用的 Provider");
        assertEquals("PROVIDER_QUOTA_EXCEEDED", task.errorCode());
        assertTrue(task.errorMessage().contains("902"), task.errorMessage());
        assertTrue(task.errorMessage().contains("备用识别服务不可用: acrcloud(未启用)"), task.errorMessage());
        assertEquals(1, auddUploads[0]);
        assertEquals(0, acrUploads[0]);
        assertEquals(0, mockCalls());
    }

    @Test
    void auddQuotaWithAcrCloudSuccessProducesCandidateAndPreservesCallChain() {
        auddResponse = "{\"status\":\"error\",\"error\":{\"error_code\":902,\"error_message\":\"quota\"}}";

        InMemoryRecognitionRepository repository = runWorkerTask("task-quota-then-success");

        RecognitionTaskRecord task = repository.tasks.get("task-quota-then-success");
        assertEquals(RecognitionTaskStatus.SUCCEEDED, task.status());
        assertEquals(AcrCloudRecognitionProvider.PROVIDER_ID, task.providerId());
        assertEquals(1, task.candidateCount());
        assertEquals("晴天", repository.findCandidates(task.id()).get(0).title());
        assertEquals(1, auddUploads[0]);
        assertEquals(1, acrUploads[0]);
        assertEquals(0, mockCalls());
        assertEquals(2, callLogs(task.id()).size(), "两个 Provider 的调用记录都应保留");
    }

    @Test
    void auddQuotaWithAcrCloudQuotaPreservesBothErrorsInTaskMessage() {
        auddResponse = "{\"status\":\"error\",\"error\":{\"error_code\":902,\"error_message\":\"quota\"}}";
        acrResponse = new AcrCloudApiResponse(200, "{\"status\":{\"code\":3003,\"msg\":\"Limit exceeded\"}}", null);

        InMemoryRecognitionRepository repository = runWorkerTask("task-both-quota");

        RecognitionTaskRecord task = repository.tasks.get("task-both-quota");
        assertEquals(RecognitionTaskStatus.FAILED, task.status());
        assertEquals(AcrCloudRecognitionProvider.PROVIDER_ID, task.providerId());
        assertEquals("PROVIDER_QUOTA_EXCEEDED", task.errorCode());
        assertTrue(task.errorMessage().contains(
                "audd=QUOTA_EXCEEDED(902) -> acrcloud=QUOTA_EXCEEDED(3003)"), task.errorMessage());
        assertEquals(2, callLogs(task.id()).size());
        assertEquals(0, mockCalls());
    }

    @Test
    void bothProvidersFailNeverCreateMockCandidate() {
        properties.settingFor(MockRecognitionProvider.PROVIDER_ID).setEnabled(true);
        auddResponse = "{\"status\":\"error\",\"error\":{\"error_code\":902,\"error_message\":\"quota\"}}";
        acrResponse = new AcrCloudApiResponse(200, "{\"status\":{\"code\":3001,\"msg\":\"Invalid Access Key\"}}", null);

        InMemoryRecognitionRepository repository = runWorkerTask("task-no-mock");

        RecognitionTaskRecord task = repository.tasks.get("task-no-mock");
        assertEquals(RecognitionTaskStatus.FAILED, task.status());
        assertEquals("PROVIDER_AUTH_INVALID", task.errorCode());
        assertTrue(repository.findCandidates(task.id()).isEmpty());
        assertEquals(0, mockCalls());
    }

    @Test
    void acrCloud3002TaskErrorKeepsVendorCodeAndMessage() {
        auddResponse = "{\"status\":\"error\",\"error\":{\"error_code\":902,\"error_message\":\"quota\"}}";
        acrResponse = new AcrCloudApiResponse(200,
                "{\"status\":{\"code\":3002,\"msg\":\"invalid parameter\"}}", null);

        InMemoryRecognitionRepository repository = runWorkerTask("task-acr-3002");

        RecognitionTaskRecord task = repository.tasks.get("task-acr-3002");
        assertEquals(RecognitionTaskStatus.FAILED, task.status());
        assertEquals(AcrCloudRecognitionProvider.PROVIDER_ID, task.providerId());
        assertEquals("PROVIDER_ERROR", task.errorCode());
        assertTrue(task.errorMessage().contains("3002"), task.errorMessage());
        assertTrue(task.errorMessage().contains("供应商说明: invalid parameter"), task.errorMessage());
        assertTrue(task.errorMessage().contains(
                "audd=QUOTA_EXCEEDED(902) -> acrcloud=UPSTREAM_ERROR(3002)"), task.errorMessage());
        assertFalse(task.errorMessage().contains(FAKE_SECRET), "任务错误文案不得泄露 Access Secret");
        assertEquals(2, callLogs(task.id()).size());
    }

    @Test
    void acrCloudMalformedResponseTaskErrorIsAccurate() {
        auddResponse = "{\"status\":\"error\",\"error\":{\"error_code\":902,\"error_message\":\"quota\"}}";
        acrResponse = new AcrCloudApiResponse(200, "<html>unexpected</html>", null);

        InMemoryRecognitionRepository repository = runWorkerTask("task-acr-malformed");

        RecognitionTaskRecord task = repository.tasks.get("task-acr-malformed");
        assertEquals(RecognitionTaskStatus.FAILED, task.status());
        assertEquals("PROVIDER_ERROR", task.errorCode());
        assertTrue(task.errorMessage().contains("INVALID_RESPONSE"), task.errorMessage());
        assertTrue(task.errorMessage().contains("响应为空或不是合法 JSON"), task.errorMessage());
        assertEquals(0, mockCalls());
        assertEquals(0, repository.findCandidates(task.id()).size());
    }

    private InMemoryRecognitionRepository runWorkerTask(String taskId) {
        InMemoryRecognitionRepository repository = new InMemoryRecognitionRepository();
        ClipRepository clipRepository = mock(ClipRepository.class);
        ConsentService consentService = mock(ConsentService.class);
        when(clipRepository.findByIdAndUserId(CLIP_ID, USER))
                .thenReturn(Optional.of(clip(ClipStatus.STORED)));
        when(consentService.requireActive(USER, CONSENT_ID))
                .thenReturn(new UploadConsentRecord(CONSENT_ID, USER, "RAW_AUDIO", "recognition",
                        NOW.minusSeconds(60), null, null, 30));
        repository.tasks.put(taskId, new RecognitionTaskRecord(taskId, USER,
                com.musicbridge.provider.recognition.RecognitionInputType.RAW_AUDIO,
                CLIP_ID, CONSENT_ID, null, "dedupe-" + taskId, null, RecognitionTaskStatus.PENDING,
                null, 0, null, null, 0, 0, "trace-" + taskId, NOW, null, null, NOW.plusSeconds(3600)));
        RecognitionProperties recognitionProperties = new RecognitionProperties();
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            RecognitionWorker worker = new RecognitionWorker(repository, clipRepository, consentService,
                    manager, properties, recognitionProperties, new FingerprintVault(),
                    eventWriter, historyService, executor, Clock.fixed(NOW, ZoneOffset.UTC));
            worker.process(taskId);
        } finally {
            executor.shutdownNow();
        }
        return repository;
    }

    private int mockCalls() {
        return recorder.recent(50).stream()
                .filter(log -> !log.cacheHit() && MockRecognitionProvider.PROVIDER_ID.equals(log.provider()))
                .mapToInt(ProviderCallLog::callCount).sum();
    }

    private List<ProviderCallLog> callLogs(String taskId) {
        List<ProviderCallLog> result = new ArrayList<>();
        for (ProviderCallLog log : recorder.recent(50)) {
            if (taskId.equals(log.taskId())) {
                result.add(log);
            }
        }
        return result;
    }

    private static ClipRecord clip(ClipStatus status) {
        return new ClipRecord(CLIP_ID, USER, CONSENT_ID, "WAV", "audio/wav", 160044, 10002,
                "a.wav", CLIP_ID + ".wav", status, NOW.minusSeconds(60), NOW.plusSeconds(1800));
    }
}
