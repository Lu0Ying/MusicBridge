package com.musicbridge.provider.deepl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * DeepL HTTP 客户端：请求头/语言映射、响应解析与错误归一（桩响应，不发真实请求）。
 */
class RestClientDeeplApiClientTest {

    private static final String BASE = "https://deepl.test";

    private ProviderProperties properties() {
        ProviderProperties properties = new ProviderProperties();
        ProviderProperties.ProviderSetting setting = new ProviderProperties.ProviderSetting();
        setting.setEnabled(true);
        setting.setApiKey("test-deepl-key");
        setting.setBaseUrl(BASE);
        properties.getEntries().put("deepl", setting);
        return properties;
    }

    @Test
    void translatesWithAuthHeaderAndTargetMapping() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientDeeplApiClient client = new RestClientDeeplApiClient(builder, new ObjectMapper(), properties());
        server.expect(requestTo(BASE + "/v2/translate"))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "DeepL-Auth-Key test-deepl-key"))
                .andExpect(content().string(containsString("\"target_lang\":\"EN\"")))
                .andExpect(content().string(containsString("\"source_lang\":\"ZH\"")))
                .andRespond(withSuccess("{\"translations\":[{\"text\":\"Hello\"},{\"text\":\"World\"}]}",
                        MediaType.APPLICATION_JSON));

        List<String> result = client.translate(List.of("你好", "世界"), "zh-CN", "en");

        server.verify();
        assertEquals(List.of("Hello", "World"), result);
    }

    @Test
    void mapsTargetLanguageCodes() {
        assertEquals("ZH-HANS", RestClientDeeplApiClient.targetLanguage("zh-CN"));
        assertEquals("ZH-HANT", RestClientDeeplApiClient.targetLanguage("zh-TW"));
        assertEquals("JA", RestClientDeeplApiClient.targetLanguage("ja"));
        assertEquals("EN-US", RestClientDeeplApiClient.targetLanguage("en-US"));
        assertEquals("EN", RestClientDeeplApiClient.sourceLanguage("en-US"));
        assertEquals("ZH", RestClientDeeplApiClient.sourceLanguage("zh-CN"));
    }

    @Test
    void missingKeyNeverSendsRequest() {
        ProviderProperties properties = new ProviderProperties();
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientDeeplApiClient client = new RestClientDeeplApiClient(builder, new ObjectMapper(), properties);

        ProviderException error = assertThrows(ProviderException.class,
                () -> client.translate(List.of("hi"), "en", "zh-CN"));
        assertEquals(ProviderErrorCode.CONFIG_ERROR, error.errorCode());
        assertEquals("API_KEY_MISSING", error.providerErrorCode());
        server.verify();
    }

    @Test
    void mapsAuthRateLimitQuotaAndServerErrorsWithoutLeakingKey() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientDeeplApiClient client = new RestClientDeeplApiClient(builder, new ObjectMapper(), properties());
        server.expect(requestTo(BASE + "/v2/translate"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("{}"));
        server.expect(requestTo(BASE + "/v2/translate"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "3").body("{}"));
        server.expect(requestTo(BASE + "/v2/translate"))
                .andRespond(withStatus(HttpStatusCode.valueOf(456)).body("{}"));
        server.expect(requestTo(BASE + "/v2/translate"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).body("{}"));
        server.expect(requestTo(BASE + "/v2/translate"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("boom"));

        ProviderException auth = assertThrows(ProviderException.class,
                () -> client.translate(List.of("hi"), "en", "zh-CN"));
        assertEquals(ProviderErrorCode.AUTH_INVALID, auth.errorCode());
        assertEquals("AUTH_FAILED", auth.providerErrorCode());
        assertFalse(String.valueOf(auth.getMessage()).contains("test-deepl-key"));

        ProviderException limited = assertThrows(ProviderException.class,
                () -> client.translate(List.of("hi"), "en", "zh-CN"));
        assertEquals(ProviderErrorCode.RATE_LIMITED, limited.errorCode());
        assertEquals(Duration.ofSeconds(3), limited.retryAfter());

        ProviderException quota = assertThrows(ProviderException.class,
                () -> client.translate(List.of("hi"), "en", "zh-CN"));
        assertEquals(ProviderErrorCode.QUOTA_EXCEEDED, quota.errorCode());

        ProviderException bad = assertThrows(ProviderException.class,
                () -> client.translate(List.of("hi"), "en", "zh-CN"));
        assertEquals(ProviderErrorCode.UNSUPPORTED_INPUT, bad.errorCode());

        ProviderException serverError = assertThrows(ProviderException.class,
                () -> client.translate(List.of("hi"), "en", "zh-CN"));
        assertEquals(ProviderErrorCode.TEMPORARY_UNAVAILABLE, serverError.errorCode());
    }

    @Test
    void invalidResponseOrLineCountMismatchIsTemporaryFailure() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientDeeplApiClient client = new RestClientDeeplApiClient(builder, new ObjectMapper(), properties());
        server.expect(requestTo(BASE + "/v2/translate"))
                .andRespond(withSuccess("not-json", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v2/translate"))
                .andRespond(withSuccess("{\"translations\":[{\"text\":\"only\"}]}", MediaType.APPLICATION_JSON));

        ProviderException jsonError = assertThrows(ProviderException.class,
                () -> client.translate(List.of("a", "b"), "zh", "en"));
        assertEquals(ProviderErrorCode.TEMPORARY_UNAVAILABLE, jsonError.errorCode());
        ProviderException countError = assertThrows(ProviderException.class,
                () -> client.translate(List.of("a", "b"), "zh", "en"));
        assertEquals(ProviderErrorCode.TEMPORARY_UNAVAILABLE, countError.errorCode());
    }

    @Test
    void providerCheckConfigRequiresKey() {
        ProviderProperties properties = new ProviderProperties();
        DeeplTranslationProvider provider = new DeeplTranslationProvider(
                (lines, source, target) -> lines, properties, java.time.Clock.systemUTC());
        assertFalse(provider.checkConfig().ready());
        assertTrue(provider.checkConfig().missingItems().contains("api-key"));

        ProviderProperties.ProviderSetting setting = new ProviderProperties.ProviderSetting();
        setting.setApiKey("key");
        properties.getEntries().put("deepl", setting);
        assertTrue(provider.checkConfig().ready());
    }
}
