package com.musicbridge.provider.deepl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.error.PermissionScope;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.http.HttpClientSupport;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * DeepL v2 translate HTTP 客户端。
 * <p>密钥只出现在 Authorization 请求头；异常消息、日志与响应均不包含密钥。</p>
 */
@Component
public class RestClientDeeplApiClient implements DeeplApiClient {

    static final String PROVIDER_ID = "deepl";
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 10000;
    private static final String DEFAULT_BASE_URL = "https://api-free.deepl.com";
    private static final String AUTH_PREFIX = "DeepL-Auth-Key ";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final ProviderProperties properties;

    @Autowired
    public RestClientDeeplApiClient(ProviderProperties properties, ObjectMapper objectMapper) {
        this(HttpClientSupport.builder(CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS), objectMapper, properties);
    }

    RestClientDeeplApiClient(RestClient.Builder builder, ObjectMapper objectMapper,
                             ProviderProperties properties) {
        this.restClient = builder.build();
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @Override
    public List<String> translate(List<String> lines, String sourceLanguage, String targetLanguage) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        ProviderProperties.ProviderSetting setting = properties.settingFor(PROVIDER_ID);
        String apiKey = setting.getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.CONFIG_ERROR,
                    "DeepL 未配置 API Key", null, "API_KEY_MISSING", null, null, null);
        }
        String base = setting.getBaseUrl() == null || setting.getBaseUrl().isBlank()
                ? DEFAULT_BASE_URL : setting.getBaseUrl().trim();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String mappedTarget = targetLanguage(targetLanguage);
        if (mappedTarget == null) {
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.UNSUPPORTED_INPUT,
                    "DeepL 不支持的目标语言", null, "UNSUPPORTED_LANGUAGE_PAIR", null, null, null);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("text", lines);
        payload.put("target_lang", mappedTarget);
        payload.put("preserve_formatting", true);
        String mappedSource = sourceLanguage(sourceLanguage);
        if (mappedSource != null) {
            payload.put("source_lang", mappedSource);
        }
        try {
            ResponseEntity<String> response = restClient.post()
                    .uri(base + "/v2/translate")
                    .header(HttpHeaders.AUTHORIZATION, AUTH_PREFIX + apiKey.trim())
                    .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .toEntity(String.class);
            return parseResponse(response.getBody(), lines.size());
        } catch (RestClientResponseException e) {
            throw normalize(e);
        } catch (ResourceAccessException e) {
            boolean timeout = e.getCause() instanceof java.net.SocketTimeoutException;
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                    "DeepL 网络不可达或超时", null, timeout ? "TIMEOUT" : "NETWORK_ERROR",
                    null, null, e);
        }
    }

    private List<String> parseResponse(String body, int expectedSize) {
        if (body == null || body.isBlank()) {
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                    "DeepL 返回空响应", null, "INVALID_RESPONSE", null, null, null);
        }
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode translations = root.path("translations");
            if (!translations.isArray() || translations.size() != expectedSize) {
                throw ProviderException.temporary(PROVIDER_ID, "DeepL 返回行数不一致", null);
            }
            List<String> result = new ArrayList<>();
            for (JsonNode item : translations) {
                result.add(item.path("text").asText(""));
            }
            return result;
        } catch (JsonProcessingException e) {
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                    "DeepL 响应无法解析", null, "INVALID_RESPONSE", null, null, e);
        }
    }

    private ProviderException normalize(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        if (status == 401 || status == 403) {
            return new ProviderException(PROVIDER_ID, ProviderErrorCode.AUTH_INVALID,
                    "DeepL 鉴权失败，请检查 API Key", null, "AUTH_FAILED", status, null, null);
        }
        if (status == 429) {
            return new ProviderException(PROVIDER_ID, ProviderErrorCode.RATE_LIMITED,
                    "DeepL 限流", null, "RATE_LIMITED", status, retryAfter(e), null);
        }
        if (status == 456) {
            return new ProviderException(PROVIDER_ID, ProviderErrorCode.QUOTA_EXCEEDED,
                    "DeepL 额度已用尽", null, "QUOTA_EXCEEDED", status, null, null);
        }
        if (status == 400) {
            return new ProviderException(PROVIDER_ID, ProviderErrorCode.UNSUPPORTED_INPUT,
                    "DeepL 请求参数被拒绝", null, "UNSUPPORTED_LANGUAGE_PAIR", status, null, null);
        }
        return new ProviderException(PROVIDER_ID, ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                "DeepL 返回 " + status, null, "UPSTREAM_ERROR", status, null, null);
    }

    private Duration retryAfter(RestClientResponseException e) {
        String header = e.getResponseHeaders() == null ? null : e.getResponseHeaders().getFirst("Retry-After");
        if (header == null || header.isBlank()) {
            return Duration.ofSeconds(1);
        }
        try {
            return Duration.ofSeconds(Math.max(1, Long.parseLong(header.trim())));
        } catch (NumberFormatException ignored) {
            return Duration.ofSeconds(1);
        }
    }

    static String sourceLanguage(String raw) {
        String code = baseCode(raw);
        if (code == null) {
            return null;
        }
        if (code.startsWith("zh")) {
            return "ZH";
        }
        int dash = code.indexOf('-');
        String base = dash > 0 ? code.substring(0, dash) : code;
        return base.toUpperCase(Locale.ROOT);
    }

    static String targetLanguage(String raw) {
        String code = baseCode(raw);
        if (code == null) {
            return null;
        }
        return switch (code) {
            case "zh", "zh-cn" -> "ZH-HANS";
            case "zh-tw" -> "ZH-HANT";
            default -> code.toUpperCase(Locale.ROOT);
        };
    }

    private static String baseCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.equals("und") || value.equals("auto") || value.length() < 2) {
            return null;
        }
        return value;
    }
}
