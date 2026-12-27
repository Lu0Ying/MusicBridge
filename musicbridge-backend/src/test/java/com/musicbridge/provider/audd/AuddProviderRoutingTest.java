package com.musicbridge.provider.audd;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.common.RequestContext;
import com.musicbridge.config.CacheProperties;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.MusicProvider;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.cache.CacheTtlPolicy;
import com.musicbridge.provider.cache.CaffeineProviderQueryCache;
import com.musicbridge.provider.cache.SingleFlight;
import com.musicbridge.provider.circuit.CircuitBreakerRegistry;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.health.ProviderConfigStatus;
import com.musicbridge.provider.health.ProviderHealth;
import com.musicbridge.provider.manager.ProviderCallExecutor;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.manager.ProviderRuntimeState;
import com.musicbridge.provider.manager.Sleeper;
import com.musicbridge.provider.mock.MockRecognitionProvider;
import com.musicbridge.provider.observability.DefaultCostEstimator;
import com.musicbridge.provider.observability.InMemoryProviderCallLogRecorder;
import com.musicbridge.provider.observability.JdbcProviderCallLogRecorder;
import com.musicbridge.provider.observability.ProviderCallLog;
import com.musicbridge.provider.observability.ProviderCallOutcome;
import com.musicbridge.provider.observability.ProviderCallLogRecorder;
import com.musicbridge.provider.observability.ProviderUsageStats;
import com.musicbridge.provider.ratelimit.RateLimiterRegistry;
import com.musicbridge.provider.recognition.DefaultRecognitionCapabilities;
import com.musicbridge.provider.recognition.RecognitionCandidate;
import com.musicbridge.provider.recognition.RecognitionCapabilities;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.provider.recognition.RecognitionProvider;
import com.musicbridge.provider.recognition.RecognitionRequest;
import com.musicbridge.provider.recognition.RecognitionResult;
import com.musicbridge.provider.registry.ProviderRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AudD 在 ProviderManager 中的选路、降级、成本与日志行为。
 * <p>全部使用假 HTTP 客户端，不访问真实 AudD，不使用真实密钥。</p>
 */
class AuddProviderRoutingTest {

    private static final String FAKE_TOKEN = "test-token-not-real";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-09T00:00:00Z"), ZoneOffset.UTC);

    private ProviderCallExecutor callExecutor = new ProviderCallExecutor();
    private final InMemoryProviderCallLogRecorder recorder = new InMemoryProviderCallLogRecorder();
    private ProviderRuntimeState runtimeState = new ProviderRuntimeState();
    private final AtomicInteger uploads = new AtomicInteger();
    private ProviderProperties properties;
    private ProviderManager manager;
    private ProviderRegistry registry;

    /** 注册表层面 AudD 是否参与识曲选路 */
    private boolean auddRoutable() {
        return registry.enabledCandidates(ProviderCapability.RECOGNITION).stream()
                .anyMatch(provider -> AuddRecognitionProvider.PROVIDER_ID.equals(provider.id()));
    }

    @AfterEach
    void tearDown() {
        callExecutor.shutdown();
    }

    @Test
    void rawAudioRoutesToAuddAndWritesCallLog() {
        properties = new ProviderProperties();
        ProviderProperties.ProviderSetting audd = enable(AuddRecognitionProvider.PROVIDER_ID, 100, 0);
        audd.setApiKey(FAKE_TOKEN);
        enable(MockRecognitionProvider.PROVIDER_ID, 999, 0);
        manager = buildManager(List.of(auddProvider(), new MockRecognitionProvider()));

        RecognitionResult result = manager.recognize(rawRequest("clip-route-1"), taskContext("task-1"));

        assertEquals(AuddRecognitionProvider.PROVIDER_ID, result.providerId());
        assertEquals(1, uploads.get());
        ProviderCallLog log = realCallLog(AuddRecognitionProvider.PROVIDER_ID);
        assertEquals(ProviderCallOutcome.SUCCESS, log.outcome());
        assertEquals("task-1", log.taskId());
    }

    @Test
    void fingerprintIsNeverRoutedToAudd() {
        properties = new ProviderProperties();
        ProviderProperties.ProviderSetting audd = enable(AuddRecognitionProvider.PROVIDER_ID, 100, 0);
        audd.setApiKey(FAKE_TOKEN);
        enable(MockRecognitionProvider.PROVIDER_ID, 999, 0);
        manager = buildManager(List.of(auddProvider(), new MockRecognitionProvider()));

        RecognitionResult result = manager.recognize(fingerprintRequest(), taskContext("task-2"));

        assertEquals(MockRecognitionProvider.PROVIDER_ID, result.providerId());
        assertEquals(0, uploads.get(), "AUDIO_FINGERPRINT 不得路由到只支持 RAW_AUDIO 的 AudD");
    }

    @Test
    void missingApiKeyKeepsAuddOutOfRouting() {
        properties = new ProviderProperties();
        enable(AuddRecognitionProvider.PROVIDER_ID, 100, 0).setApiKey("");
        enable(MockRecognitionProvider.PROVIDER_ID, 999, 0);
        manager = buildManager(List.of(auddProvider(), new MockRecognitionProvider()));

        RecognitionResult result = manager.recognize(rawRequest("clip-no-key"), taskContext("task-3"));

        assertEquals(MockRecognitionProvider.PROVIDER_ID, result.providerId());
        assertEquals(0, uploads.get(), "未配置 Token 不得发起真实调用");
        assertFalse(properties.settingFor(AuddRecognitionProvider.PROVIDER_ID).isEnabled(),
                "缺少 Token 时启动期即置为 disabled");
        assertFalse(auddRoutable(), "未配置 Token 时 AudD 不得参与选路（不能带病尝试）");
    }

    @Test
    void configuredTokenMakesAuddRoutable() {
        properties = new ProviderProperties();
        enable(AuddRecognitionProvider.PROVIDER_ID, 100, 0).setApiKey(FAKE_TOKEN);
        manager = buildManager(List.of(auddProvider()));

        assertTrue(auddRoutable(), "Token 已配置时 AudD 必须参与选路");
        RecognitionResult result = manager.recognize(rawRequest("clip-token"), taskContext("task-token"));
        assertEquals(AuddRecognitionProvider.PROVIDER_ID, result.providerId());
        assertEquals(1, uploads.get(), "假 HTTP 客户端只计数，不发真实请求");
    }

    @Test
    void unknownCostIsRecordedAsNull() {
        properties = new ProviderProperties();
        ProviderProperties.ProviderSetting audd = enable(AuddRecognitionProvider.PROVIDER_ID, 100, 0);
        audd.setApiKey(FAKE_TOKEN);
        audd.setCostPerUnit(null);
        manager = buildManager(List.of(auddProvider()));

        manager.recognize(rawRequest("clip-cost-null"), taskContext("task-4"));

        ProviderCallLog log = realCallLog(AuddRecognitionProvider.PROVIDER_ID);
        assertNull(log.estimatedCost(), "成本未知必须写 NULL，禁止用 0 伪装免费");
    }

    @Test
    void timeoutFallsBackToNextProviderAndLogsTimeout() {
        properties = new ProviderProperties();
        ProviderProperties.ProviderSetting audd = enable(AuddRecognitionProvider.PROVIDER_ID, 100, 0);
        audd.setApiKey(FAKE_TOKEN);
        audd.setTimeoutMs(50);
        enable(MockRecognitionProvider.PROVIDER_ID, 999, 0);
        AuddRecognitionProvider slowAudd = new AuddRecognitionProvider(properties,
                (token, name, type, bytes) -> {
                    uploads.incrementAndGet();
                    try {
                        Thread.sleep(300);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return new AuddApiResponse(200, "{\"status\":\"success\",\"result\":null}", null);
                },
                (userId, clipId) -> Optional.of(new AuddAudioClip(new byte[]{1}, "clip.mp3", "audio/mpeg", 10_000)),
                new ObjectMapper(), CLOCK);
        manager = buildManager(List.of(slowAudd, new MockRecognitionProvider()));

        RecognitionResult result = manager.recognize(rawRequest("clip-timeout"), taskContext("task-5"));

        assertEquals(MockRecognitionProvider.PROVIDER_ID, result.providerId());
        assertEquals(ProviderCallOutcome.TIMEOUT, realCallLog(AuddRecognitionProvider.PROVIDER_ID).outcome());
    }

    @Test
    void providerCallLogFailureDoesNotBreakRecognition() {
        properties = new ProviderProperties();
        ProviderProperties.ProviderSetting audd = enable(AuddRecognitionProvider.PROVIDER_ID, 100, 0);
        audd.setApiKey(FAKE_TOKEN);
        JdbcProviderCallLogRecorder failing = new JdbcProviderCallLogRecorder(new JdbcTemplate() {
            @Override
            public int update(String sql, Object... args) {
                throw new org.springframework.dao.DataAccessResourceFailureException("log db unavailable");
            }
        });
        manager = buildManager(List.of(auddProvider()), failing);

        RecognitionResult result = manager.recognize(rawRequest("clip-log-fail"), taskContext("task-6"));

        assertEquals(AuddRecognitionProvider.PROVIDER_ID, result.providerId());
        assertTrue(result.hasMatch(), "调用日志写失败必须降级为告警，不影响识曲任务");
    }

    @Test
    void lowerPriorityNumberIsSelectedFirstSoAcrcloud90WouldBeatAudd100() {
        properties = new ProviderProperties();
        enable(AuddRecognitionProvider.PROVIDER_ID, 100, 0).setApiKey(FAKE_TOKEN);
        enable("acrcloud", 90, 0);
        ScriptedRecognitionProvider audd = new ScriptedRecognitionProvider(AuddRecognitionProvider.PROVIDER_ID);
        ScriptedRecognitionProvider acrcloud = new ScriptedRecognitionProvider("acrcloud");
        manager = buildManager(List.of(audd, acrcloud));

        RecognitionResult result = manager.recognize(rawRequest("clip-priority"), taskContext("task-7"));

        assertEquals("acrcloud", result.providerId(),
                "优先级数值越小越先选；此前 acrcloud=90 会抢在 audd=100 之前");
        assertEquals(0, audd.calls.get());
        assertEquals(1, acrcloud.calls.get());
    }

    @Test
    void auddWithPriority100BeatsAcrcloudAfterConfigFix() {
        properties = new ProviderProperties();
        enable(AuddRecognitionProvider.PROVIDER_ID, 100, 0).setApiKey(FAKE_TOKEN);
        enable("acrcloud", 110, 0);
        ScriptedRecognitionProvider audd = new ScriptedRecognitionProvider(AuddRecognitionProvider.PROVIDER_ID);
        ScriptedRecognitionProvider acrcloud = new ScriptedRecognitionProvider("acrcloud");
        manager = buildManager(List.of(audd, acrcloud));

        RecognitionResult result = manager.recognize(rawRequest("clip-priority-fixed"), taskContext("task-8"));

        assertEquals(AuddRecognitionProvider.PROVIDER_ID, result.providerId());
        assertEquals(0, acrcloud.calls.get());
    }

    @Test
    void auddInternalError19UsesLimitedRetryAndOneBilledLogRowPerAttempt() {
        properties = new ProviderProperties();
        ProviderProperties.ProviderSetting audd = enable(AuddRecognitionProvider.PROVIDER_ID, 100, 1);
        audd.setApiKey(FAKE_TOKEN);
        audd.setCostPerUnit(new java.math.BigDecimal("0.005"));
        AuddRecognitionProvider failing = new AuddRecognitionProvider(properties,
                (token, name, type, bytes) -> {
                    uploads.incrementAndGet();
                    return new AuddApiResponse(200,
                            "{\"status\":\"error\",\"error\":{\"error_code\":19,\"error_message\":\"internal\"}}", null);
                },
                (userId, clipId) -> Optional.of(new AuddAudioClip(new byte[]{1}, "clip.mp3", "audio/mpeg", 10_000)),
                new ObjectMapper(), CLOCK);
        manager = buildManager(List.of(failing));

        assertThrows(ProviderException.class,
                () -> manager.recognize(rawRequest("clip-error-19"), taskContext("task-9")));

        assertEquals(2, uploads.get(), "error_code 19 在 maxRetries=1 下仅做一次有限退避重试");
        List<ProviderCallLog> logs = recorder.recent(20).stream()
                .filter(log -> !log.cacheHit() && AuddRecognitionProvider.PROVIDER_ID.equals(log.provider()))
                .sorted(java.util.Comparator.comparingInt(ProviderCallLog::retryCount))
                .toList();
        assertEquals(List.of(0, 1), logs.stream().map(ProviderCallLog::retryCount).toList(),
                "每次物理调用各有一行日志，便于核对重复计费");
        logs.forEach(log -> assertEquals(0, new java.math.BigDecimal("0.005").compareTo(log.estimatedCost()),
                "每行按单次调用计成本"));
    }

    @Test
    void http5xxDoesNotAutoReuploadToAvoidDoubleBilling() {
        properties = new ProviderProperties();
        ProviderProperties.ProviderSetting audd = enable(AuddRecognitionProvider.PROVIDER_ID, 100, 3);
        audd.setApiKey(FAKE_TOKEN);
        AuddRecognitionProvider failing = new AuddRecognitionProvider(properties,
                (token, name, type, bytes) -> {
                    uploads.incrementAndGet();
                    return new AuddApiResponse(503, "{}", null);
                },
                (userId, clipId) -> Optional.of(new AuddAudioClip(new byte[]{1}, "clip.mp3", "audio/mpeg", 10_000)),
                new ObjectMapper(), CLOCK);
        manager = buildManager(List.of(failing));

        ProviderException error = assertThrows(ProviderException.class,
                () -> manager.recognize(rawRequest("clip-http-5xx"), taskContext("task-5xx")));

        assertEquals(ProviderErrorCode.UPSTREAM_ERROR, error.errorCode());
        assertEquals(1, uploads.get(), "HTTP 5xx 可能已被计费，不得默认重复上传");
        assertEquals(1, recorder.recent(20).stream()
                .filter(log -> !log.cacheHit() && AuddRecognitionProvider.PROVIDER_ID.equals(log.provider()))
                .count());
    }

    @Test
    void officialQuotaErrorDoesNotRetryWhenNoOtherRealProviderExists() {
        properties = new ProviderProperties();
        ProviderProperties.ProviderSetting audd = enable(AuddRecognitionProvider.PROVIDER_ID, 100, 3);
        audd.setApiKey(FAKE_TOKEN);
        AuddRecognitionProvider failing = new AuddRecognitionProvider(properties,
                (token, name, type, bytes) -> {
                    uploads.incrementAndGet();
                    return new AuddApiResponse(200,
                            "{\"status\":\"error\",\"error\":{\"error_code\":902,\"error_message\":\"quota\"}}", null);
                },
                (userId, clipId) -> Optional.of(new AuddAudioClip(new byte[]{1}, "clip.mp3", "audio/mpeg", 10_000)),
                new ObjectMapper(), CLOCK);
        manager = buildManager(List.of(failing));

        ProviderException error = assertThrows(ProviderException.class,
                () -> manager.recognize(rawRequest("clip-quota"), taskContext("task-quota")));

        assertEquals(ProviderErrorCode.QUOTA_EXCEEDED, error.errorCode());
        assertEquals("902", error.providerErrorCode());
        assertEquals(1, uploads.get(), "配额错误不得重试");
    }

    @Test
    void authAndUpstreamErrorsDoNotFallBackToMock() {
        for (String code : List.of("900", "904")) {
            callExecutor.shutdown();
            callExecutor = new ProviderCallExecutor();
            runtimeState = new ProviderRuntimeState();
            uploads.set(0);
            properties = new ProviderProperties();
            ProviderProperties.ProviderSetting audd = enable(AuddRecognitionProvider.PROVIDER_ID, 100, 3);
            audd.setApiKey(FAKE_TOKEN);
            enable(MockRecognitionProvider.PROVIDER_ID, 999, 0);
            AuddRecognitionProvider failing = new AuddRecognitionProvider(properties,
                    (token, name, type, bytes) -> {
                        uploads.incrementAndGet();
                        return new AuddApiResponse(200,
                                "{\"status\":\"error\",\"error\":{\"error_code\":" + code + "}}", null);
                    },
                    (userId, clipId) -> Optional.of(new AuddAudioClip(
                            new byte[]{1}, "clip.mp3", "audio/mpeg", 10_000)),
                    new ObjectMapper(), CLOCK);
            manager = buildManager(List.of(failing, new MockRecognitionProvider()));

            ProviderException error = assertThrows(ProviderException.class,
                    () -> manager.recognize(rawRequest("clip-" + code), taskContext("task-" + code)));
            assertFalse(error.errorCode() == ProviderErrorCode.NO_MATCH, "error_code " + code + " 不得被 Mock 覆盖");
            assertEquals(1, uploads.get());
            assertTrue(recorder.recent(20).stream().noneMatch(
                    log -> !log.cacheHit() && MockRecognitionProvider.PROVIDER_ID.equals(log.provider())),
                    "error_code " + code + " 不应触发 Mock 伪造结果");
        }
    }

    @Test
    void demoProfileMockFallbackWouldMaskRealNoMatch() {
        properties = new ProviderProperties();
        ProviderProperties.ProviderSetting audd = enable(AuddRecognitionProvider.PROVIDER_ID, 100, 0);
        audd.setApiKey(FAKE_TOKEN);
        enable(MockRecognitionProvider.PROVIDER_ID, 999, 0);
        AuddRecognitionProvider noMatchAudd = new AuddRecognitionProvider(properties,
                (token, name, type, bytes) -> {
                    uploads.incrementAndGet();
                    return new AuddApiResponse(200, "{\"status\":\"success\",\"result\":null}", null);
                },
                (userId, clipId) -> Optional.of(new AuddAudioClip(new byte[]{1}, "clip.mp3", "audio/mpeg", 10_000)),
                new ObjectMapper(), CLOCK);
        manager = buildManager(List.of(noMatchAudd, new MockRecognitionProvider()));

        RecognitionResult result = manager.recognize(rawRequest("clip-demo-fallback"), taskContext("task-10"));

        assertEquals(1, uploads.get());
        assertEquals(MockRecognitionProvider.PROVIDER_ID, result.providerId(),
                "local/演示环境若保留 Mock，AudD 无匹配会静默回落到 Mock，污染真实联调证据");
    }

    @Test
    void localDefaultMockDisabledDoesNotOverwriteAuddNoMatch() {
        properties = new ProviderProperties();
        ProviderProperties.ProviderSetting audd = enable(AuddRecognitionProvider.PROVIDER_ID, 100, 0);
        audd.setApiKey(FAKE_TOKEN);
        ProviderProperties.ProviderSetting mock = enable(MockRecognitionProvider.PROVIDER_ID, 999, 0);
        mock.setEnabled(false); // 与 application-local.yml 的默认配置一致
        AuddRecognitionProvider noMatchAudd = new AuddRecognitionProvider(properties,
                (token, name, type, bytes) -> {
                    uploads.incrementAndGet();
                    return new AuddApiResponse(200, "{\"status\":\"success\",\"result\":null}", null);
                },
                (userId, clipId) -> Optional.of(new AuddAudioClip(new byte[]{1}, "clip.mp3", "audio/mpeg", 10_000)),
                new ObjectMapper(), CLOCK);
        manager = buildManager(List.of(noMatchAudd, new MockRecognitionProvider()));

        ProviderException error = assertThrows(ProviderException.class,
                () -> manager.recognize(rawRequest("clip-local-no-match"), taskContext("task-local")));

        assertEquals(ProviderErrorCode.NO_MATCH, error.errorCode());
        assertEquals(1, uploads.get());
        assertTrue(recorder.recent(20).stream().noneMatch(
                log -> !log.cacheHit() && MockRecognitionProvider.PROVIDER_ID.equals(log.provider())),
                "Mock 已关闭时不得产生任何 mock-recognition 调用日志");
    }

    @Test
    void auddNoMatchWithMockDisabledStaysNoMatchAndInventsNoCandidate() {
        properties = new ProviderProperties();
        ProviderProperties.ProviderSetting audd = enable(AuddRecognitionProvider.PROVIDER_ID, 100, 0);
        audd.setApiKey(FAKE_TOKEN);
        AuddRecognitionProvider noMatchAudd = new AuddRecognitionProvider(properties,
                (token, name, type, bytes) -> {
                    uploads.incrementAndGet();
                    return new AuddApiResponse(200, "{\"status\":\"success\",\"result\":null}", null);
                },
                (userId, clipId) -> Optional.of(new AuddAudioClip(new byte[]{1}, "clip.mp3", "audio/mpeg", 10_000)),
                new ObjectMapper(), CLOCK);
        // 只注册 AudD，等价于 Mock 被显式禁用
        manager = buildManager(List.of(noMatchAudd));

        ProviderException error = assertThrows(ProviderException.class,
                () -> manager.recognize(rawRequest("clip-no-match-only"), taskContext("task-11")));

        assertEquals(ProviderErrorCode.NO_MATCH, error.errorCode(),
                "无匹配必须保持 NO_MATCH，不能编造候选，也不能回落到不存在的 Mock");
        assertEquals(1, uploads.get());
        assertEquals(ProviderCallOutcome.NO_MATCH,
                realCallLog(AuddRecognitionProvider.PROVIDER_ID).outcome());
    }

    // ---------------------------------------------------------------- 测试辅助

    private AuddRecognitionProvider auddProvider() {
        return new AuddRecognitionProvider(properties,
                (token, name, type, bytes) -> {
                    uploads.incrementAndGet();
                    return new AuddApiResponse(200, """
                            {"status":"success","result":{"artist":"周杰伦","title":"晴天","album":"叶惠美"}}
                            """, null);
                },
                (userId, clipId) -> Optional.of(new AuddAudioClip(new byte[]{1, 2, 3}, "clip.mp3",
                        "audio/mpeg", 10_000)),
                new ObjectMapper(), CLOCK);
    }

    private ProviderCallLog realCallLog(String providerId) {
        return recorder.recent(20).stream()
                .filter(log -> !log.cacheHit() && providerId.equals(log.provider()))
                .findFirst().orElseThrow();
    }

    private ProviderProperties.ProviderSetting enable(String providerId, int priority, int maxRetries) {
        ProviderProperties.ProviderSetting setting = new ProviderProperties.ProviderSetting();
        setting.setEnabled(true);
        setting.setPriority(priority);
        setting.setMaxRetries(maxRetries);
        setting.setRequestsPerSecond(1000);
        setting.setBurstCapacity(1000);
        setting.setTimeoutMs(2000);
        properties.getEntries().put(providerId, setting);
        return setting;
    }

    private ProviderManager buildManager(List<MusicProvider> providers) {
        return buildManager(providers, recorder);
    }

    private ProviderManager buildManager(List<MusicProvider> providers, ProviderCallLogRecorder logRecorder) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("test");
        registry = new ProviderRegistry(providers, properties, environment);
        CircuitBreakerRegistry circuitRegistry = new CircuitBreakerRegistry(properties, CLOCK);
        CacheProperties cacheProperties = new CacheProperties();
        return new ProviderManager(registry, properties, new CaffeineProviderQueryCache(cacheProperties),
                new CacheTtlPolicy(cacheProperties), new SingleFlight(), new RateLimiterRegistry(properties),
                callExecutor, circuitRegistry, runtimeState, logRecorder, new ProviderUsageStats(),
                new DefaultCostEstimator(properties), Sleeper.noop(), CLOCK);
    }

    private static RequestContext taskContext(String taskId) {
        return RequestContext.withTask(taskId, "user-1", 5, 2);
    }

    private static RecognitionRequest rawRequest(String clipId) {
        return new RecognitionRequest(RecognitionInputType.RAW_AUDIO, clipId, null, null, "consent-1", "zh");
    }

    private static RecognitionRequest fingerprintRequest() {
        return new RecognitionRequest(RecognitionInputType.AUDIO_FINGERPRINT, null, "fp-1",
                Duration.ofSeconds(10), null, "zh");
    }

    private static RecognitionResult success(String providerId) {
        return new RecognitionResult(List.of(new RecognitionCandidate("晴天", List.of("周杰伦"),
                "叶惠美", Duration.ofSeconds(269), null, 0.95, Map.of("MBID", "mock-1"), null)),
                providerId, Instant.now());
    }

    /** 仅用于优先级行为验证的假 Provider，不发起外部调用。 */
    private static final class ScriptedRecognitionProvider implements RecognitionProvider {

        private final String id;
        private final AtomicInteger calls = new AtomicInteger();

        private ScriptedRecognitionProvider(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public ProviderCapability capability() {
            return ProviderCapability.RECOGNITION;
        }

        @Override
        public RecognitionCapabilities capabilities() {
            return new DefaultRecognitionCapabilities(Set.of(RecognitionInputType.RAW_AUDIO), false, false, false);
        }

        @Override
        public RecognitionResult recognize(RecognitionRequest request, RequestContext ctx) {
            calls.incrementAndGet();
            return success(id);
        }

        @Override
        public ProviderConfigStatus checkConfig() {
            return ProviderConfigStatus.ok();
        }

        @Override
        public ProviderHealth probeHealth() {
            return ProviderHealth.ok("test");
        }
    }
}
