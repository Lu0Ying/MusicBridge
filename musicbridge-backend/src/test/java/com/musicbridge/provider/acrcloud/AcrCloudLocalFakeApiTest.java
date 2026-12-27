package com.musicbridge.provider.acrcloud;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.FAKE_HOST;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.FAKE_KEY;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.FAKE_SECRET;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.enable;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.managerOf;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.rawRequest;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.taskContext;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 本地自建假 ACRCloud HTTP 服务：验证真实 multipart 传输、HMAC 签名、错误码与调用日志。
 * <p>只监听 127.0.0.1 随机端口，绝不访问真实 ACRCloud，也不使用真实凭据。</p>
 */
class AcrCloudLocalFakeApiTest {

    private static final long TIMESTAMP = 1767225600L;
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.ofEpochSecond(TIMESTAMP), ZoneOffset.UTC);
    private static final byte[] AUDIO = asciiAudio(160_044);

    private HttpServer server;
    private com.musicbridge.config.ProviderProperties properties;
    private com.musicbridge.provider.manager.ProviderRuntimeState runtimeState;
    private com.musicbridge.provider.observability.InMemoryProviderCallLogRecorder recorder;
    private com.musicbridge.provider.manager.ProviderCallExecutor callExecutor;
    private com.musicbridge.provider.manager.ProviderManager manager;
    private volatile String scenario;
    private final List<Captured> captured = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            captured.add(new Captured(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    new String(body, StandardCharsets.ISO_8859_1)));
            FakeResponse response = responseFor(scenario);
            byte[] out = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(response.status(), out.length);
            try (var os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        server.start();

        properties = new com.musicbridge.config.ProviderProperties();
        var setting = enable(properties, AcrCloudRecognitionProvider.PROVIDER_ID, 110, 0);
        setting.setApiKey(FAKE_KEY);
        setting.setAccessSecret(FAKE_SECRET);
        setting.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        runtimeState = new com.musicbridge.provider.manager.ProviderRuntimeState();
        recorder = new com.musicbridge.provider.observability.InMemoryProviderCallLogRecorder();
        callExecutor = new com.musicbridge.provider.manager.ProviderCallExecutor();

        RestClientAcrCloudApiClient client = new RestClientAcrCloudApiClient(RestClient.builder(),
                RestClientAcrCloudApiClient.endpointOf(setting.getBaseUrl()), FIXED_CLOCK);
        var provider = new AcrCloudRecognitionProvider(properties, client,
                (userId, clipId) -> Optional.of(new com.musicbridge.provider.audd.AuddAudioClip(
                        AUDIO, "clip.wav", "audio/wav", 10_002)),
                new com.fasterxml.jackson.databind.ObjectMapper(), FIXED_CLOCK);
        manager = managerOf(properties, runtimeState, recorder, callExecutor, List.of(provider));
    }

    @AfterEach
    void tearDown() {
        callExecutor.shutdown();
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void multipartFieldsSignatureAndSecretIsolation() {
        scenario = "success";
        captured.clear();
        var result = manager.recognize(rawRequest("clip-acr-1"), taskContext("task-acr-1"));

        assertEquals("晴天", result.candidates().get(0).title());
        assertEquals(AcrCloudRecognitionProvider.PROVIDER_ID, result.providerId());
        assertEquals(1, captured.size());
        Captured req = captured.get(0);
        assertEquals("POST", req.method());
        assertEquals("/v1/identify", req.path());
        assertTrue(req.contentType().startsWith("multipart/form-data"));
        assertTrue(req.body().contains("name=\"sample\"") && req.body().contains("filename=\"clip.wav\""));
        assertTrue(hasField(req.body(), "sample_bytes", Integer.toString(AUDIO.length)));
        assertTrue(hasField(req.body(), "access_key", FAKE_KEY));
        assertTrue(hasField(req.body(), "data_type", "audio"));
        assertTrue(hasField(req.body(), "signature_version", "1"));
        assertTrue(hasField(req.body(), "timestamp", Long.toString(TIMESTAMP)));
        assertTrue(hasField(req.body(), "signature",
                AcrCloudSignature.sign(FAKE_SECRET, FAKE_KEY, TIMESTAMP)));
        assertFalse(req.body().contains(FAKE_SECRET), "Access Secret 不得出现在请求参数中");
        assertEquals(com.musicbridge.provider.observability.ProviderCallOutcome.SUCCESS,
                recorder.recent(5).get(0).outcome());
    }

    @Test
    void errorScenariosDoNotRetryAndWriteCallLogs() {
        check("no_match", com.musicbridge.provider.error.ProviderErrorCode.NO_MATCH,
                "1001", 1, false);
        check("auth", com.musicbridge.provider.error.ProviderErrorCode.AUTH_INVALID,
                "3001", 1, true);
        runtimeState.enableProvider(AcrCloudRecognitionProvider.PROVIDER_ID);
        check("quota", com.musicbridge.provider.error.ProviderErrorCode.QUOTA_EXCEEDED,
                "3003", 1, false);
        check("temporary", com.musicbridge.provider.error.ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                "3000", 1, false);
        check("unknown", com.musicbridge.provider.error.ProviderErrorCode.UPSTREAM_ERROR,
                "3014", 1, false);
        check("code3002", com.musicbridge.provider.error.ProviderErrorCode.UPSTREAM_ERROR,
                "3002", 1, false);
        check("auth1011", com.musicbridge.provider.error.ProviderErrorCode.AUTH_INVALID,
                "1011", 1, true);
        runtimeState.enableProvider(AcrCloudRecognitionProvider.PROVIDER_ID);
        check("http429", com.musicbridge.provider.error.ProviderErrorCode.RATE_LIMITED,
                "HTTP_429", 1, false);
        check("http500", com.musicbridge.provider.error.ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                "HTTP_500", 1, false);
    }

    @Test
    void malformedResponsesKeepAccurateVendorDetail() {
        for (String name : List.of("malformed", "missing_code")) {
            runtimeState.enableProvider(AcrCloudRecognitionProvider.PROVIDER_ID);
            scenario = name;
            captured.clear();
            com.musicbridge.provider.error.ProviderException error = assertThrows(
                    com.musicbridge.provider.error.ProviderException.class,
                    () -> manager.recognize(rawRequest("clip-" + name), taskContext("task-" + name)));
            assertEquals(com.musicbridge.provider.error.ProviderErrorCode.UPSTREAM_ERROR,
                    error.errorCode(), name + ": " + error.getMessage());
            assertEquals("INVALID_RESPONSE", error.providerErrorCode(), name);
            assertNotNull(error.vendorDetail(), name);
            assertEquals(1, captured.size(), name);
            assertEquals("INVALID_RESPONSE", recorder.recent(10).get(0).providerErrorCode(), name);
        }
    }

    private void check(String name, com.musicbridge.provider.error.ProviderErrorCode expectedCode,
                       String expectedRaw, int expectedUploads, boolean expectDisabled) {
        runtimeState.enableProvider(AcrCloudRecognitionProvider.PROVIDER_ID);
        scenario = name;
        captured.clear();
        com.musicbridge.provider.error.ProviderException error = assertThrows(
                com.musicbridge.provider.error.ProviderException.class,
                () -> manager.recognize(rawRequest("clip-" + name), taskContext("task-" + name)));
        assertEquals(expectedCode, error.errorCode(), name);
        if (!expectedCode.equals(com.musicbridge.provider.error.ProviderErrorCode.NO_MATCH)) {
            assertEquals(expectedRaw, error.providerErrorCode(), name);
        }
        assertEquals(expectedUploads, captured.size(), name + " 不得重复上传");
        assertEquals(expectDisabled, runtimeState.isDisabled(AcrCloudRecognitionProvider.PROVIDER_ID), name);
        var logs = recorder.recent(20);
        assertEquals(AcrCloudRecognitionProvider.PROVIDER_ID, logs.get(0).provider(), name);
        if (!expectedCode.equals(com.musicbridge.provider.error.ProviderErrorCode.NO_MATCH)) {
            assertEquals(expectedRaw, logs.get(0).providerErrorCode(), name);
        } else {
            assertEquals(com.musicbridge.provider.observability.ProviderCallOutcome.NO_MATCH,
                    logs.get(0).outcome(), name);
        }
    }

    private static boolean hasField(String multipartBody, String name, String value) {
        return multipartBody.contains("name=\"" + name + "\"")
                && multipartBody.contains("\r\n\r\n" + value + "\r\n");
    }

    private static FakeResponse responseFor(String name) {
        return switch (name) {
            case "success" -> new FakeResponse(200, """
                    {"status":{"code":0,"msg":"Success"},"metadata":{"music":[{
                      "title":"晴天","artists":[{"name":"周杰伦"}],"album":{"name":"叶惠美"},
                      "duration_ms":269000,"release_date":"2003-07-31","score":100,
                      "acrid":"f34aa641057cd7ff2874212799cbd828","external_ids":{"isrc":["TWA120300001"]}
                    }]}}
                    """);
            case "no_match" -> new FakeResponse(200, "{\"status\":{\"code\":1001,\"msg\":\"No result\"}}");
            case "auth" -> new FakeResponse(200, "{\"status\":{\"code\":3001,\"msg\":\"Missing/Invalid Access Key\"}}");
            case "quota" -> new FakeResponse(200, "{\"status\":{\"code\":3003,\"msg\":\"Limit exceeded\"}}");
            case "temporary" -> new FakeResponse(200, "{\"status\":{\"code\":3000,\"msg\":\"http error\"}}");
            case "unknown" -> new FakeResponse(200, "{\"status\":{\"code\":3014,\"msg\":\"unknown\"}}");
            case "code3002" -> new FakeResponse(200,
                    "{\"status\":{\"code\":3002,\"msg\":\"invalid parameter\"}}");
            case "auth1011" -> new FakeResponse(200,
                    "{\"status\":{\"code\":1011,\"msg\":\"Unauthorized\"}}");
            case "http429" -> new FakeResponse(429, "{}");
            case "http500" -> new FakeResponse(500, "{}");
            case "malformed" -> new FakeResponse(200, "<html>bad gateway</html>");
            case "missing_code" -> new FakeResponse(200, "{\"status\":{\"msg\":\"missing code\"}}");
            default -> new FakeResponse(200, "{}");
        };
    }

    private static byte[] asciiAudio(int size) {
        byte[] data = new byte[size];
        Arrays.fill(data, (byte) 'A');
        return data;
    }

    private record FakeResponse(int status, String body) {
    }

    private record Captured(String method, String path, String contentType, String body) {
    }
}
