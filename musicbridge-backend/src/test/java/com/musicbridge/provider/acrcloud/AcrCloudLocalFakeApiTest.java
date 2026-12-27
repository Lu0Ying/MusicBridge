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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.FAKE_HOST;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.FAKE_KEY;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.FAKE_SECRET;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.enable;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.managerOf;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.rawRequest;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.taskContext;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
                    exchange.getRequestHeaders().getFirst("Content-Length"),
                    exchange.getRequestHeaders().getFirst("Transfer-Encoding"),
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
    void multipartStructureMatchesOfficialAcrCloudContract() {
        scenario = "success";
        captured.clear();
        var result = manager.recognize(rawRequest("clip-acr-contract"), taskContext("task-acr-contract"));

        Captured req = captured.get(0);
        assertTrue(req.contentType().toLowerCase().startsWith("multipart/form-data;"),
                "整体 Content-Type 必须是 multipart/form-data，且由 Spring 自动生成 boundary");
        assertNotNull(req.contentLength(), "整包必须发送固定 Content-Length，而不是 chunked 传输");
        assertEquals(Integer.toString(req.body().getBytes(StandardCharsets.ISO_8859_1).length),
                req.contentLength(), "Content-Length 必须等于 multipart 实际字节数");
        assertNull(req.transferEncoding(), "不得使用 Transfer-Encoding: chunked");
        Map<String, Part> parts = parseMultipart(req.contentType(), req.body());
        assertEquals(List.of("sample", "sample_bytes", "access_key", "data_type",
                "signature_version", "timestamp", "signature"), new ArrayList<>(parts.keySet()));

        Part sample = parts.get("sample");
        assertTrue(sample.headers().contains("Content-Disposition: form-data; name=\"sample\"; filename=\"clip.wav\""),
                sample.headers());
        assertTrue(sample.headers().contains("Content-Type: application/octet-stream"),
                "sample 必须遵循官方 Java 示例使用 application/octet-stream：" + sample.headers());
        assertFalse(sample.headers().contains("audio/wav"), "不得透传 audio/wav 作为 sample 媒体类型");
        assertFalse(sample.headers().contains("Content-Length"), "part 级 Content-Length 不符合 RFC 7578");
        assertArrayEquals(AUDIO, sample.content(), "sample 二进制内容必须与片段字节完全一致");
        for (Map.Entry<String, Part> entry : parts.entrySet()) {
            if (!"sample".equals(entry.getKey())) {
                assertFalse(entry.getValue().headers().contains("Content-Type"),
                        "文本 part 不应带默认 text/plain 头：" + entry.getKey());
                assertFalse(entry.getValue().headers().contains("Content-Length"),
                        "文本 part 不应带 part 级 Content-Length：" + entry.getKey());
            }
        }

        String sampleBytes = new String(parts.get("sample_bytes").content(), StandardCharsets.UTF_8);
        assertEquals(Integer.toString(AUDIO.length), sampleBytes);
        assertEquals(sample.content().length, Integer.parseInt(sampleBytes),
                "sample_bytes 必须等于实际上传的 sample 字节数");
        assertEquals(FAKE_KEY, new String(parts.get("access_key").content(), StandardCharsets.UTF_8));
        assertEquals(AcrCloudSignature.DATA_TYPE,
                new String(parts.get("data_type").content(), StandardCharsets.UTF_8));
        assertEquals(AcrCloudSignature.SIGNATURE_VERSION,
                new String(parts.get("signature_version").content(), StandardCharsets.UTF_8));
        assertEquals(Long.toString(TIMESTAMP),
                new String(parts.get("timestamp").content(), StandardCharsets.UTF_8));
        assertEquals(AcrCloudSignature.sign(FAKE_SECRET, FAKE_KEY, TIMESTAMP),
                new String(parts.get("signature").content(), StandardCharsets.UTF_8));
        assertFalse(req.body().contains(FAKE_SECRET), "Access Secret 不得出现在请求中");
        assertEquals("晴天", result.candidates().get(0).title());
    }

    @Test
    void code3002KeepsExactVendorDetail() {
        runtimeState.enableProvider(AcrCloudRecognitionProvider.PROVIDER_ID);
        scenario = "code3002";
        captured.clear();
        com.musicbridge.provider.error.ProviderException error = assertThrows(
                com.musicbridge.provider.error.ProviderException.class,
                () -> manager.recognize(rawRequest("clip-3002"), taskContext("task-3002")));
        assertEquals(com.musicbridge.provider.error.ProviderErrorCode.UPSTREAM_ERROR, error.errorCode());
        assertEquals("3002", error.providerErrorCode());
        assertEquals("Invalid http content type", error.vendorDetail());
        assertTrue(error.getMessage().contains("Invalid http content type"), error.getMessage());
        assertEquals("3002", recorder.recent(5).get(0).providerErrorCode());
        assertEquals(1, captured.size(), "3002 不得自动重试");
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

    /** 按 HTTP Content-Type 中的 boundary 严格解析 multipart，逐段校验头与原始字节 */
    private static Map<String, Part> parseMultipart(String contentType, String body) {
        Matcher boundaryMatcher = Pattern.compile("boundary=(?:\"([^\"]+)\"|([^;\\s]+))")
                .matcher(contentType);
        assertTrue(boundaryMatcher.find(), "整体 Content-Type 缺少有效 boundary: " + contentType);
        String boundary = boundaryMatcher.group(1) != null ? boundaryMatcher.group(1) : boundaryMatcher.group(2);
        assertTrue(boundary != null && !boundary.isBlank(), "boundary 不能为空");

        Map<String, Part> parts = new LinkedHashMap<>();
        for (String segment : body.split(Pattern.quote("--" + boundary))) {
            String part = segment.startsWith("\r\n") ? segment.substring(2) : segment;
            int sep = part.indexOf("\r\n\r\n");
            if (sep < 0) {
                continue;
            }
            String headers = part.substring(0, sep);
            String raw = part.substring(sep + 4);
            String content = raw.endsWith("\r\n") ? raw.substring(0, raw.length() - 2) : raw;
            Matcher nameMatcher = Pattern.compile("name=\"([^\"]+)\"").matcher(headers);
            if (nameMatcher.find()) {
                parts.put(nameMatcher.group(1),
                        new Part(headers, content.getBytes(StandardCharsets.ISO_8859_1)));
            }
        }
        return parts;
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
                    "{\"status\":{\"code\":3002,\"msg\":\"Invalid http content type\"}}");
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

    private record Captured(String method, String path, String contentType, String contentLength,
                            String transferEncoding, String body) {
    }

    private record Part(String headers, byte[] content) {
    }
}
