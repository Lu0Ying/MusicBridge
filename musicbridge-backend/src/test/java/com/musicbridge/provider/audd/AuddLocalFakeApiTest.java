package com.musicbridge.provider.audd;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.common.RequestContext;
import com.musicbridge.config.CacheProperties;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.error.ErrorCatalog;
import com.musicbridge.provider.cache.CacheTtlPolicy;
import com.musicbridge.provider.cache.CaffeineProviderQueryCache;
import com.musicbridge.provider.cache.SingleFlight;
import com.musicbridge.provider.circuit.CircuitBreakerRegistry;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.manager.ProviderCallExecutor;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.manager.ProviderRuntimeState;
import com.musicbridge.provider.manager.Sleeper;
import com.musicbridge.provider.observability.DefaultCostEstimator;
import com.musicbridge.provider.observability.InMemoryProviderCallLogRecorder;
import com.musicbridge.provider.observability.ProviderCallLog;
import com.musicbridge.provider.observability.ProviderUsageStats;
import com.musicbridge.provider.ratelimit.RateLimiterRegistry;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.provider.recognition.RecognitionRequest;
import com.musicbridge.provider.recognition.RecognitionResult;
import com.musicbridge.provider.registry.ProviderRegistry;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 本地自建假 AudD HTTP 服务，验证真实 multipart 传输、错误码解析、重试与调用日志。
 * <p>只监听 127.0.0.1 随机端口，绝不访问 api.audd.io，也不使用真实密钥。</p>
 */
class AuddLocalFakeApiTest {

    private static final String FAKE_TOKEN = "local-fake-token-only-in-junit";
    private static final Clock CLOCK = Clock.systemUTC();

    private HttpServer server;
    private ProviderProperties properties;
    private ProviderRuntimeState runtimeState;
    private InMemoryProviderCallLogRecorder recorder;
    private ProviderManager manager;
    private ProviderCallExecutor callExecutor;
    private volatile String currentScenario;
    private final List<CapturedRequest> captured = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            captured.add(new CapturedRequest(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    new String(body, StandardCharsets.ISO_8859_1), body.length));
            FakeResponse response = responseFor(currentScenario);
            byte[] out = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(response.status(), out.length);
            try (var os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        server.start();

        properties = new ProviderProperties();
        ProviderProperties.ProviderSetting audd = new ProviderProperties.ProviderSetting();
        audd.setEnabled(true);
        audd.setPriority(100);
        audd.setMaxRetries(1);
        audd.setApiKey(FAKE_TOKEN);
        audd.setRequestsPerSecond(1000);
        audd.setBurstCapacity(1000);
        audd.setTimeoutMs(2000);
        properties.getEntries().put(AuddRecognitionProvider.PROVIDER_ID, audd);

        runtimeState = new ProviderRuntimeState();
        recorder = new InMemoryProviderCallLogRecorder();
        callExecutor = new ProviderCallExecutor();

        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        RestClientAuddApiClient client = new RestClientAuddApiClient(RestClient.builder(), endpoint);
        AuddRecognitionProvider provider = new AuddRecognitionProvider(properties, client,
                (userId, clipId) -> Optional.of(new AuddAudioClip(new byte[160044], "clip.wav", "audio/wav", 10_000)),
                new ObjectMapper(), CLOCK);
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("test");
        ProviderRegistry registry = new ProviderRegistry(List.of(provider), properties, env);
        CacheProperties cacheProperties = new CacheProperties();
        manager = new ProviderManager(registry, properties,
                new CaffeineProviderQueryCache(cacheProperties), new CacheTtlPolicy(cacheProperties),
                new SingleFlight(), new RateLimiterRegistry(properties), callExecutor,
                new CircuitBreakerRegistry(properties, CLOCK), runtimeState, recorder,
                new ProviderUsageStats(), new DefaultCostEstimator(properties), Sleeper.noop(), CLOCK);
    }

    @AfterEach
    void tearDown() {
        callExecutor.shutdown();
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void officialHttp200ErrorCodesMapToExactCategoriesAndRetryRules() {
        check("900", ProviderErrorCode.AUTH_INVALID, 1, true, "PROVIDER_AUTH_INVALID", "900");
        check("902", ProviderErrorCode.QUOTA_EXCEEDED, 1, false, "PROVIDER_QUOTA_EXCEEDED", "902");
        check("904", ProviderErrorCode.UPSTREAM_ERROR, 1, false, "PROVIDER_ERROR", "904");
        check("700", ProviderErrorCode.UPSTREAM_ERROR, 1, false, "PROVIDER_ERROR", "700");
        check("300", ProviderErrorCode.UNSUPPORTED_INPUT, 1, false, "INVALID_AUDIO", "300");
        check("19", ProviderErrorCode.TEMPORARY_UNAVAILABLE, 2, false, "PROVIDER_UNAVAILABLE", "19");
        check("99999", ProviderErrorCode.UPSTREAM_ERROR, 1, false, "PROVIDER_ERROR", "99999");
    }

    @Test
    void successNoMatchOptionalFieldsAndHttp5xx() {
        // 正常匹配（官方字段齐全）
        currentScenario = "success";
        captured.clear();
        RecognitionResult result = manager.recognize(request("clip-success"), context("task-success"));
        assertEquals("晴天", result.candidates().get(0).title());
        assertEquals(List.of("周杰伦"), result.candidates().get(0).artists());
        assertEquals(1, captured.size());
        assertEquals(1, callLogs("task-success").size());
        assertEquals(com.musicbridge.provider.observability.ProviderCallOutcome.SUCCESS,
                callLogs("task-success").get(0).outcome());
        assertMultipart(captured.get(0));

        // 可选字段缺失
        currentScenario = "minimal";
        captured.clear();
        RecognitionResult minimal = manager.recognize(request("clip-minimal"), context("task-minimal"));
        assertEquals("T", minimal.candidates().get(0).title());
        assertEquals(1, captured.size());

        // success + result:null 保持 NO_MATCH
        currentScenario = "no_match";
        captured.clear();
        ProviderException noMatch = assertProviderException("no_match");
        assertEquals(ProviderErrorCode.NO_MATCH, noMatch.errorCode());
        assertEquals(1, captured.size());

        // HTTP 5xx 不重复上传，避免重复计费
        currentScenario = "http_500";
        captured.clear();
        ProviderException serverError = assertProviderException("http_500");
        assertEquals(ProviderErrorCode.UPSTREAM_ERROR, serverError.errorCode());
        assertEquals("HTTP_500", serverError.providerErrorCode());
        assertEquals(1, captured.size(), "HTTP 5xx 不得自动重复上传");
        assertEquals(1, callLogs("task-http_500").size());
        assertFalse(runtimeState.isDisabled(AuddRecognitionProvider.PROVIDER_ID));
    }

    private void check(String errorCode,
                       ProviderErrorCode expected,
                       int expectedUploads,
                       boolean expectDisabled,
                       String expectedUiCode,
                       String expectedProviderErrorCode) {
        // 各错误码独立验收：鉴权错误会停用 Provider，此处恢复运行时状态以继续后续场景
        runtimeState.enableProvider(AuddRecognitionProvider.PROVIDER_ID);
        currentScenario = "err_" + errorCode;
        captured.clear();
        ProviderException error = assertProviderException("err_" + errorCode);
        assertEquals(expected, error.errorCode(), "error_code=" + errorCode);
        assertEquals(expectedProviderErrorCode, error.providerErrorCode());
        assertEquals(expectedUploads, captured.size(), "error_code=" + errorCode + " 的物理上传次数");
        assertEquals(expectedUploads, callLogs("task-err_" + errorCode).size(),
                "error_code=" + errorCode + " 的调用日志行数");
        assertEquals(expectDisabled, runtimeState.isDisabled(AuddRecognitionProvider.PROVIDER_ID),
                "error_code=" + errorCode + " 的停用状态");
        for (CapturedRequest req : captured) {
            assertMultipart(req);
        }
        // 对应后端任务错误码必须在 ErrorCatalog 中有明确、非空白文案
        assertNotNull(ErrorCatalog.lookup(expectedUiCode), "UI 错误码 " + expectedUiCode + " 必须已注册");
        assertFalse(ErrorCatalog.lookup(expectedUiCode).message().isBlank());
        if (!"19".equals(errorCode)) {
            assertFalse(ErrorCatalog.lookup(expectedUiCode).retryable(), "业务错误不应提示可重试");
        }
    }

    private ProviderException assertProviderException(String clipId) {
        try {
            manager.recognize(request(clipId), context("task-" + clipId));
            return fail("期望抛出 ProviderException: " + clipId);
        } catch (ProviderException e) {
            assertFalse(e.getMessage().contains(FAKE_TOKEN), "异常文案不得包含 Token");
            return e;
        }
    }

    private List<ProviderCallLog> callLogs(String taskId) {
        return recorder.recent(100).stream()
                .filter(log -> !log.cacheHit() && AuddRecognitionProvider.PROVIDER_ID.equals(log.provider())
                        && taskId.equals(log.taskId()))
                .toList();
    }

    private static void assertMultipart(CapturedRequest req) {
        assertEquals("POST", req.method());
        assertEquals("/", req.path());
        assertTrue(req.contentType().startsWith("multipart/form-data"));
        assertTrue(req.body().contains("name=\"api_token\""));
        assertTrue(req.body().contains(FAKE_TOKEN));
        assertTrue(req.body().contains("name=\"return\""));
        assertTrue(req.body().contains("timecode,apple_music,spotify,deezer"));
        assertTrue(req.body().contains("name=\"file\"; filename=\"clip.wav\""));
        assertTrue(req.body().contains("audio/wav"));
    }

    private static RecognitionRequest request(String clipId) {
        return new RecognitionRequest(RecognitionInputType.RAW_AUDIO, clipId, null, null, "consent-1", "zh");
    }

    private static RequestContext context(String taskId) {
        return RequestContext.withTask(taskId, "user-1", 5, 2);
    }

    private static FakeResponse responseFor(String scenario) {
        if (scenario == null) {
            return new FakeResponse(200, "{\"status\":\"success\",\"result\":null}");
        }
        return switch (scenario) {
            case "success" -> new FakeResponse(200, """
                    {"status":"success","result":{"artist":"周杰伦","title":"晴天","album":"叶惠美",
                    "release_date":"2003-11-05","label":"阿尔发","timecode":"01:12",
                    "song_link":"https://lis.tn/example","apple_music":{"id":"local-apple"},
                    "spotify":{"id":"local-spotify"},"deezer":{"id":"local-deezer"}}}
                    """);
            case "minimal" -> new FakeResponse(200, "{\"status\":\"success\",\"result\":{\"artist\":\"A\",\"title\":\"T\"}}");
            case "no_match" -> new FakeResponse(200, "{\"status\":\"success\",\"result\":null}");
            case "http_500" -> new FakeResponse(500, "{\"status\":\"error\",\"error_message\":\"upstream\"}");
            default -> {
                if (scenario.startsWith("err_")) {
                    String code = scenario.substring(4);
                    yield new FakeResponse(200, "{\"status\":\"error\",\"error\":{\"error_code\":"
                            + code + ",\"error_message\":\"reason " + code + "\"}}");
                }
                yield new FakeResponse(200, "{\"status\":\"success\",\"result\":null}");
            }
        };
    }

    private record FakeResponse(int status, String body) {
    }

    private record CapturedRequest(String method, String path, String contentType, String body, int bytes) {
    }
}
