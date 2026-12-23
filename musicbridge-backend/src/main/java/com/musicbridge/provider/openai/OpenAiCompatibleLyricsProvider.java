package com.musicbridge.provider.openai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.common.RequestContext;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.health.ProviderConfigStatus;
import com.musicbridge.provider.health.ProviderHealth;
import com.musicbridge.provider.http.HttpClientSupport;
import com.musicbridge.provider.lyricsdraft.LyricsDraftProvider;
import com.musicbridge.provider.lyricsdraft.LyricsDraftRequest;
import com.musicbridge.provider.lyricsdraft.LyricsDraftResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 通用 OpenAI Chat Completions 兼容 Provider（M7 AI 原创歌词草稿）。
 * <p>厂商解耦：baseUrl / model / apiKey 全部由配置或设置提供，默认关闭。
 * 仅生成全新原创歌词草稿，系统提示明确禁止还原、补全或仿写现有受版权保护歌曲歌词。
 * 异常消息、日志与响应不包含 API Key。</p>
 */
@Component
public class OpenAiCompatibleLyricsProvider implements LyricsDraftProvider {

    public static final String PROVIDER_ID = "openai-compatible";
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 30000;
    private static final String SYSTEM_PROMPT = """
            你是 MusicBridge 的原创歌词草稿助手。请只根据用户给出的主题、情绪、风格与结构要求，创作全新的原创歌词草稿。
            必须遵守：
            1) 不得还原、补全、续写、复刻或高度仿写任何现有受版权保护的歌曲歌词；
            2) 如果用户要求生成某首已有歌曲的原版歌词或近似仿写，只回复“无法协助生成已有歌曲歌词”，不要提供歌词；
            3) 不要输出 LRC 时间戳、同步时间轴或声称与原曲同步；
            4) 只输出歌词正文，不要输出解释、道歉或额外说明。
            所有输出都只是原创创作草稿，不是任何歌曲的原版歌词。""";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final ProviderProperties properties;
    private final Clock clock;

    @Autowired
    public OpenAiCompatibleLyricsProvider(ProviderProperties properties, ObjectMapper objectMapper, Clock clock) {
        this(HttpClientSupport.builder(CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS), objectMapper, properties, clock);
    }

    OpenAiCompatibleLyricsProvider(RestClient.Builder builder, ObjectMapper objectMapper,
                                   ProviderProperties properties, Clock clock) {
        this.restClient = builder.build();
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public String id() {
        return PROVIDER_ID;
    }

    @Override
    public ProviderCapability capability() {
        return ProviderCapability.LYRICS_GENERATION;
    }

    @Override
    public LyricsDraftResult generate(LyricsDraftRequest request, RequestContext ctx) {
        ProviderProperties.ProviderSetting setting = properties.settingFor(PROVIDER_ID);
        ProviderConfigStatus config = checkConfig();
        if (!config.ready()) {
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.CONFIG_ERROR,
                    "AI 歌词生成 Provider 配置不完整: " + config.missingItems(), null,
                    "CONFIG_MISSING", null, null, null);
        }
        String baseUrl = trimTrailingSlash(setting.getBaseUrl());
        String endpoint = baseUrl.endsWith("/chat/completions") ? baseUrl : baseUrl + "/chat/completions";
        String model = setting.getModel().trim();
        String apiKey = setting.getApiKey() == null ? "" : setting.getApiKey().trim();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("temperature", 0.7);
        payload.put("stream", false);
        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", SYSTEM_PROMPT));
        messages.add(Map.of("role", "user", "content", userPrompt(request)));
        payload.put("messages", messages);

        try {
            RestClient.RequestBodySpec requestSpec = restClient.post()
                    .uri(URI.create(endpoint))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON);
            if (!apiKey.isBlank()) {
                requestSpec = requestSpec.header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey);
            }
            String body = requestSpec.body(payload).retrieve().body(String.class);
            return parseResponse(body, model);
        } catch (RestClientResponseException e) {
            throw normalize(e);
        } catch (ResourceAccessException e) {
            boolean timeout = hasCause(e, SocketTimeoutException.class);
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                    timeout ? "模型服务响应超时" : "模型服务网络不可达", null,
                    timeout ? "TIMEOUT" : "NETWORK_ERROR", null, null, e);
        } catch (IllegalArgumentException e) {
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.CONFIG_ERROR,
                    "模型服务地址非法", null, "CONFIG_MISSING", null, null, null);
        }
    }

    private String userPrompt(LyricsDraftRequest request) {
        StringBuilder builder = new StringBuilder();
        builder.append("创作主题：").append(request.theme().trim()).append('\n');
        builder.append("目标语言：").append(request.targetLanguage().trim()).append('\n');
        if (request.mood() != null && !request.mood().isBlank()) {
            builder.append("情绪：").append(request.mood().trim()).append('\n');
        }
        if (request.style() != null && !request.style().isBlank()) {
            builder.append("风格：").append(request.style().trim()).append('\n');
        }
        if (request.structure() != null && !request.structure().isBlank()) {
            builder.append("结构要求：").append(request.structure().trim()).append('\n');
        }
        builder.append("请生成全新的原创歌词草稿，不要还原或仿写任何已有歌曲歌词。");
        return builder.toString();
    }

    private LyricsDraftResult parseResponse(String body, String model) {
        if (body == null || body.isBlank()) {
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                    "模型服务返回空响应", null, "INVALID_RESPONSE", null, null, null);
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(body);
        } catch (JsonProcessingException e) {
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                    "模型服务响应无法解析", null, "INVALID_RESPONSE", null, null, e);
        }
        JsonNode choices = root.path("choices");
        if (!choices.isArray() || choices.isEmpty()) {
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                    "模型服务响应缺少 choices", null, "INVALID_RESPONSE", null, null, null);
        }
        JsonNode message = choices.get(0).path("message");
        JsonNode content = message.path("content");
        if (!content.isTextual()) {
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                    "模型服务响应缺少文本内容", null, "INVALID_RESPONSE", null, null, null);
        }
        String responseModel = root.path("model").isTextual() && !root.path("model").asText().isBlank()
                ? root.path("model").asText() : model;
        return new LyricsDraftResult(content.asText(), PROVIDER_ID, responseModel, clock.instant());
    }

    private ProviderException normalize(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        String body = safeBody(e);
        if (status == 401 || status == 403) {
            return new ProviderException(PROVIDER_ID, ProviderErrorCode.AUTH_INVALID,
                    "模型服务 API Key 无效或已过期", null, "AUTH_INVALID", status, null, null);
        }
        if (status == 429) {
            boolean quota = body.toLowerCase(Locale.ROOT).contains("quota")
                    || body.toLowerCase(Locale.ROOT).contains("insufficient_quota");
            if (quota) {
                return new ProviderException(PROVIDER_ID, ProviderErrorCode.QUOTA_EXCEEDED,
                        "模型服务额度已用完", null, "QUOTA_EXCEEDED", status, null, null);
            }
            return new ProviderException(PROVIDER_ID, ProviderErrorCode.RATE_LIMITED,
                    "模型服务限流", null, "RATE_LIMITED", status, retryAfter(e), null);
        }
        if (status == 400 || status == 422) {
            return new ProviderException(PROVIDER_ID, ProviderErrorCode.UNSUPPORTED_INPUT,
                    "模型服务拒绝了请求参数", null, "INPUT_INVALID", status, null, null);
        }
        if (status == 404) {
            return new ProviderException(PROVIDER_ID, ProviderErrorCode.CONFIG_ERROR,
                    "模型服务地址不存在", null, "CONFIG_MISSING", status, null, null);
        }
        return new ProviderException(PROVIDER_ID, ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                "模型服务返回 " + status, null, "PROVIDER_UNAVAILABLE", status, null, null);
    }

    private String safeBody(RestClientResponseException e) {
        try {
            String body = e.getResponseBodyAsString();
            return body == null ? "" : body.length() > 2000 ? body.substring(0, 2000) : body;
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private Duration retryAfter(RestClientResponseException e) {
        String header = e.getResponseHeaders() == null ? null : e.getResponseHeaders().getFirst("Retry-After");
        if (header == null || header.isBlank()) {
            return Duration.ofSeconds(5);
        }
        try {
            return Duration.ofSeconds(Math.max(1, Long.parseLong(header.trim())));
        } catch (NumberFormatException ignored) {
            return Duration.ofSeconds(5);
        }
    }

    private static boolean hasCause(Throwable throwable, Class<? extends Throwable> type) {
        Throwable current = throwable;
        while (current != null) {
            if (type.isInstance(current)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static String trimTrailingSlash(String value) {
        String trimmed = value == null ? "" : value.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    @Override
    public ProviderConfigStatus checkConfig() {
        ProviderProperties.ProviderSetting setting = properties.settingFor(PROVIDER_ID);
        List<String> missing = new ArrayList<>();
        String baseUrl = setting.getBaseUrl() == null ? "" : setting.getBaseUrl().trim();
        boolean validUrl = false;
        if (baseUrl.isBlank()) {
            missing.add("base-url");
        } else {
            try {
                URI uri = URI.create(baseUrl);
                String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
                validUrl = (scheme.equals("http") || scheme.equals("https")) && uri.getHost() != null;
            } catch (IllegalArgumentException ignored) {
                validUrl = false;
            }
            if (!validUrl) {
                missing.add("base-url");
            }
        }
        String model = setting.getModel() == null ? "" : setting.getModel().trim();
        if (model.isBlank()) {
            missing.add("model");
        }
        String apiKey = setting.getApiKey() == null ? "" : setting.getApiKey().trim();
        if (apiKey.isBlank() && !isLoopback(baseUrl)) {
            missing.add("api-key");
        }
        return missing.isEmpty() ? ProviderConfigStatus.ok() : ProviderConfigStatus.missing(
                missing.toArray(new String[0]));
    }

    private static boolean isLoopback(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(baseUrl.trim());
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            return host.equals("127.0.0.1") || host.equals("localhost") || host.equals("::1");
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    @Override
    public ProviderHealth probeHealth() {
        return ProviderHealth.unknown("AI 歌词生成按用户主动触发生成，不参与主动探测");
    }
}
