package com.musicbridge.provider.openai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.common.RequestContext;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.health.ProviderConfigStatus;
import com.musicbridge.provider.lyricsdraft.LyricsDraftRequest;
import com.musicbridge.provider.lyricsdraft.LyricsDraftResult;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * OpenAI 兼容歌词草稿 Provider：默认配置、请求/响应、错误归一与密钥保护（桩 HTTP）。
 */
class OpenAiCompatibleLyricsProviderTest {

    private static final String BASE = "https://llm.test/v1";
    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void checkConfigRequiresBaseUrlModelAndKeyForRemoteService() {
        ProviderProperties properties = new ProviderProperties();
        OpenAiCompatibleLyricsProvider provider = provider(RestClient.builder(), properties);

        ProviderConfigStatus empty = provider.checkConfig();
        assertFalse(empty.ready());
        assertTrue(empty.missingItems().containsAll(java.util.List.of("base-url", "model", "api-key")));

        ProviderProperties.ProviderSetting setting = properties.getEntries()
                .computeIfAbsent(OpenAiCompatibleLyricsProvider.PROVIDER_ID,
                        id -> new ProviderProperties.ProviderSetting());
        setting.setBaseUrl("http://127.0.0.1:11434/v1");
        setting.setModel("local-model");
        assertTrue(provider.checkConfig().ready(), "回环本地服务允许不配置 API Key");

        setting.setBaseUrl(BASE);
        assertFalse(provider.checkConfig().ready(), "远程服务缺少 API Key 必须提示配置缺失");
        setting.setApiKey("test-secret-key");
        assertTrue(provider.checkConfig().ready());
        assertFalse(provider.checkConfig().toString().contains("test-secret-key"));
    }

    @Test
    void generatesDraftWithOpenAiCompatibleRequestAndNeverLeaksKey() throws Exception {
        ProviderProperties properties = propertiesWithConfig();
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        OpenAiCompatibleLyricsProvider provider = provider(builder, properties);
        server.expect(requestTo(BASE + "/chat/completions"))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer test-secret-key"))
                .andExpect(request -> {
                    String body = ((org.springframework.mock.http.client.MockClientHttpRequest) request)
                            .getBodyAsString();
                    JsonNode root = objectMapper.readTree(body);
                    assertEquals("test-model", root.path("model").asText());
                    assertTrue(root.path("messages").isArray());
                    assertTrue(root.path("messages").toString().contains("原创"));
                    assertTrue(root.path("messages").toString().contains("雨夜"));
                    assertEquals(false, root.path("stream").asBoolean());
                    assertFalse(body.contains("test-secret-key"));
                })
                .andRespond(withSuccess("""
                        {"model":"test-model-2026","choices":[{"message":{"role":"assistant",
                         "content":"[Verse]\\n雨落在窗边\\n[Chorus]\\n我们向前"}}]}
                        """, MediaType.APPLICATION_JSON));

        LyricsDraftResult result = provider.generate(
                new LyricsDraftRequest("雨夜归途", "zh-CN", "安静", "民谣", "主歌/副歌"), ctx());

        server.verify();
        assertEquals("openai-compatible", result.providerId());
        assertEquals("test-model-2026", result.model());
        assertTrue(result.content().contains("雨落在窗边"));
        assertFalse(result.content().contains("test-secret-key"));
        assertEquals(NOW, result.generatedAt());
    }

    @Test
    void mapsAuthQuotaRateLimitUpstreamAndInputErrors() {
        assertProviderError(HttpStatus.UNAUTHORIZED, "AUTH_INVALID", ProviderErrorCode.AUTH_INVALID);
        assertProviderError(HttpStatus.FORBIDDEN, "AUTH_INVALID", ProviderErrorCode.AUTH_INVALID);
        assertProviderError(HttpStatus.TOO_MANY_REQUESTS, "QUOTA_EXCEEDED", ProviderErrorCode.QUOTA_EXCEEDED,
                "{\"error\":{\"code\":\"insufficient_quota\"}}");
        assertProviderError(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", ProviderErrorCode.RATE_LIMITED, "{}");
        assertProviderError(HttpStatus.BAD_REQUEST, "INPUT_INVALID", ProviderErrorCode.UNSUPPORTED_INPUT);
        assertProviderError(HttpStatus.INTERNAL_SERVER_ERROR, "PROVIDER_UNAVAILABLE",
                ProviderErrorCode.TEMPORARY_UNAVAILABLE);
    }

    @Test
    void invalidResponseOrEmptyContentIsHandledExplicitly() {
        ProviderProperties properties = propertiesWithConfig();
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        OpenAiCompatibleLyricsProvider provider = provider(builder, properties);
        server.expect(requestTo(BASE + "/chat/completions"))
                .andRespond(withSuccess("not-json", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/chat/completions"))
                .andRespond(withSuccess("{\"choices\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/chat/completions"))
                .andRespond(withSuccess("{\"choices\":[{\"message\":{\"content\":\"   \"}}]}",
                        MediaType.APPLICATION_JSON));

        ProviderException invalidJson = assertThrows(ProviderException.class,
                () -> provider.generate(request(), ctx()));
        assertEquals("INVALID_RESPONSE", invalidJson.providerErrorCode());
        ProviderException missingChoices = assertThrows(ProviderException.class,
                () -> provider.generate(request(), ctx()));
        assertEquals("INVALID_RESPONSE", missingChoices.providerErrorCode());
        LyricsDraftResult empty = provider.generate(request(), ctx());
        assertTrue(empty.content().isBlank());
        server.verify();
    }

    private void assertProviderError(HttpStatus status, String expectedProviderCode,
                                     ProviderErrorCode expectedError) {
        assertProviderError(status, expectedProviderCode, expectedError, "{}");
    }

    private void assertProviderError(HttpStatus status, String expectedProviderCode,
                                     ProviderErrorCode expectedError, String body) {
        ProviderProperties properties = propertiesWithConfig();
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        OpenAiCompatibleLyricsProvider provider = provider(builder, properties);
        server.expect(requestTo(BASE + "/chat/completions"))
                .andRespond(withStatus(status).contentType(MediaType.APPLICATION_JSON).body(body));
        ProviderException error = assertThrows(ProviderException.class,
                () -> provider.generate(request(), ctx()));
        server.verify();
        assertEquals(expectedProviderCode, error.providerErrorCode());
        assertEquals(expectedError, error.errorCode());
        assertFalse(String.valueOf(error.getMessage()).contains("test-secret-key"));
    }

    private static ProviderProperties propertiesWithConfig() {
        ProviderProperties properties = new ProviderProperties();
        ProviderProperties.ProviderSetting setting = properties.getEntries()
                .computeIfAbsent(OpenAiCompatibleLyricsProvider.PROVIDER_ID,
                        id -> new ProviderProperties.ProviderSetting());
        setting.setEnabled(true);
        setting.setBaseUrl(BASE);
        setting.setModel("test-model");
        setting.setApiKey("test-secret-key");
        return properties;
    }

    private OpenAiCompatibleLyricsProvider provider(RestClient.Builder builder, ProviderProperties properties) {
        return new OpenAiCompatibleLyricsProvider(builder, objectMapper, properties,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static LyricsDraftRequest request() {
        return new LyricsDraftRequest("雨夜归途", "zh-CN", "安静", "民谣", "主歌/副歌");
    }

    private static RequestContext ctx() {
        return RequestContext.withBudget("user-1", 1, 0);
    }
}
