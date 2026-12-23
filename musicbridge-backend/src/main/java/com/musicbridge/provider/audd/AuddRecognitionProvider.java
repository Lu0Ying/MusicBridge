package com.musicbridge.provider.audd;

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
import com.musicbridge.provider.recognition.DefaultRecognitionCapabilities;
import com.musicbridge.provider.recognition.RecognitionCandidate;
import com.musicbridge.provider.recognition.RecognitionCapabilities;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.provider.recognition.RecognitionProvider;
import com.musicbridge.provider.recognition.RecognitionRequest;
import com.musicbridge.provider.recognition.RecognitionResult;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * AudD 识别适配器：只做请求映射、HTTP 调用与响应归一。
 * <p>能力声明只包含 {@link RecognitionInputType#RAW_AUDIO}：AudD 标准接口不接受 Chromaprint 指纹。
 * 选择、预算、重试、切换、熔断与调用日志全部由 {@code ProviderManager} 负责，本类不自行重试。
 * 密钥只从配置（环境变量占位）读取，任何异常与日志都不得包含密钥或完整响应体。</p>
 */
@Component
public class AuddRecognitionProvider implements RecognitionProvider {

    public static final String PROVIDER_ID = "audd";

    /** 标准接口只分析前 12 秒，超长片段显式拒绝而不是静默截断 */
    static final int MAX_AUDIO_SECONDS = 12;

    private static final RecognitionCapabilities CAPABILITIES = new DefaultRecognitionCapabilities(
            Set.of(RecognitionInputType.RAW_AUDIO), false, false, false);

    private final ProviderProperties properties;
    private final AuddApiClient apiClient;
    private final AuddClipAudioSource audioSource;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public AuddRecognitionProvider(ProviderProperties properties,
                                   AuddApiClient apiClient,
                                   AuddClipAudioSource audioSource,
                                   ObjectMapper objectMapper,
                                   Clock clock) {
        this.properties = properties;
        this.apiClient = apiClient;
        this.audioSource = audioSource;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Override
    public String id() {
        return PROVIDER_ID;
    }

    @Override
    public ProviderCapability capability() {
        return ProviderCapability.RECOGNITION;
    }

    @Override
    public RecognitionCapabilities capabilities() {
        return CAPABILITIES;
    }

    @Override
    public int maxAudioDurationSeconds() {
        return MAX_AUDIO_SECONDS;
    }

    @Override
    public RecognitionResult recognize(RecognitionRequest request, RequestContext ctx) {
        if (request == null || request.inputType() != RecognitionInputType.RAW_AUDIO) {
            throw ProviderException.unsupportedInput(id(), "AudD 仅支持 RAW_AUDIO");
        }
        if (request.clipId() == null || request.clipId().isBlank()) {
            throw ProviderException.unsupportedInput(id(), "RAW_AUDIO 缺少 clipId");
        }
        String apiToken = properties.settingFor(PROVIDER_ID).getApiKey();
        if (apiToken == null || apiToken.isBlank()) {
            throw ProviderException.of(id(), ProviderErrorCode.CONFIG_ERROR, "缺少 AudD api-key");
        }

        String userId = ctx == null ? null : ctx.userId();
        AuddAudioClip clip = audioSource.load(userId, request.clipId())
                .orElseThrow(() -> ProviderException.unsupportedInput(id(), "片段不存在、已过期或不可读"));
        long durationMs = request.audioDuration() != null
                ? request.audioDuration().toMillis() : clip.durationMs();
        if (durationMs > MAX_AUDIO_SECONDS * 1000L) {
            throw ProviderException.unsupportedInput(id(),
                    "AudD 标准接口仅分析前 " + MAX_AUDIO_SECONDS + " 秒，片段时长超限");
        }

        AuddApiResponse response;
        try {
            response = apiClient.upload(apiToken, clip.fileName(), clip.contentType(), clip.bytes());
        } catch (ProviderException e) {
            throw e;
        } catch (org.springframework.web.client.ResourceAccessException e) {
            boolean timeout = hasTimeout(e);
            throw new ProviderException(id(), ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                    timeout ? "AudD 请求超时" : "AudD 网络不可达", null,
                    timeout ? "TIMEOUT" : "NETWORK_ERROR", null, null, e);
        } catch (RuntimeException e) {
            // 网络失败、DNS、连接重置等统一归为临时不可用，由 ProviderManager 决定重试与切换
            throw new ProviderException(id(), ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                    "AudD 调用异常", null, "NETWORK_ERROR", null, null, e);
        }
        return parse(response);
    }

    private static boolean hasTimeout(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof java.net.SocketTimeoutException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    @Override
    public ProviderConfigStatus checkConfig() {
        String apiKey = properties.settingFor(PROVIDER_ID).getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            return ProviderConfigStatus.missing("api-key");
        }
        return ProviderConfigStatus.ok();
    }

    @Override
    public ProviderHealth probeHealth() {
        // 主动探测会产生真实计费，默认不实现，仅返回未探测状态
        return ProviderHealth.unknown("AudD 主动探测未启用，避免产生计费调用");
    }

    // ---------------------------------------------------------------- 响应归一

    private RecognitionResult parse(AuddApiResponse response) {
        int status = response.statusCode();
        if (status == 401) {
            throw httpError(ProviderErrorCode.AUTH_INVALID, status);
        }
        if (status == 402) {
            throw httpError(ProviderErrorCode.QUOTA_EXCEEDED, status);
        }
        if (status == 403) {
            // 未知范围按账号级处理：停用 Provider，避免同一密钥继续失败
            throw httpError(ProviderErrorCode.PERMISSION_DENIED, status);
        }
        if (status == 429) {
            throw ProviderException.rateLimited(id(), "AudD 返回 429 限流", response.retryAfter());
        }
        if (status == 400 || status == 413 || status == 415 || status == 422) {
            throw httpError(ProviderErrorCode.UNSUPPORTED_INPUT, status);
        }
        if (status == 404) {
            throw httpError(ProviderErrorCode.CONFIG_ERROR, status);
        }
        if (status >= 500) {
            throw httpError(ProviderErrorCode.TEMPORARY_UNAVAILABLE, status);
        }
        if (status < 200 || status >= 300) {
            throw httpError(ProviderErrorCode.TEMPORARY_UNAVAILABLE, status);
        }

        JsonNode root = readTree(response.body());
        String auddStatus = root.path("status").asText("");
        if ("success".equals(auddStatus)) {
            return successResult(root.get("result"));
        }
        if ("error".equals(auddStatus)) {
            // 官方错误码表尚未核实：保留原始码并按临时故障保守处理
            String providerCode = text(root.path("error"), "error_code");
            throw new ProviderException(id(), ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                    "AudD 返回 error 状态", null, providerCode, status, null, null);
        }
        throw ProviderException.of(id(), ProviderErrorCode.TEMPORARY_UNAVAILABLE, "AudD 响应缺少有效 status");
    }

    private RecognitionResult successResult(JsonNode result) {
        if (result == null || result.isNull()) {
            return emptyResult();
        }
        String title = text(result, "title");
        if (title == null || title.isBlank()) {
            // 标题缺失无法构成可用候选，按无匹配处理，不伪造
            return emptyResult();
        }
        List<String> artists = artists(result);
        RecognitionCandidate candidate = new RecognitionCandidate(
                title,
                artists,
                text(result, "album"),
                duration(result),
                releaseDate(result),
                confidence(result),
                externalIds(result),
                null);
        return new RecognitionResult(List.of(candidate), id(), clock.instant());
    }

    private RecognitionResult emptyResult() {
        return new RecognitionResult(List.of(), id(), clock.instant());
    }

    private List<String> artists(JsonNode result) {
        JsonNode array = result.get("artists");
        if (array != null && array.isArray()) {
            List<String> values = new ArrayList<>();
            array.forEach(node -> {
                String value = node.asText("");
                if (!value.isBlank()) {
                    values.add(value);
                }
            });
            if (!values.isEmpty()) {
                return values;
            }
        }
        String artist = text(result, "artist");
        return artist == null || artist.isBlank() ? List.of() : List.of(artist);
    }

    private Duration duration(JsonNode result) {
        JsonNode node = result.get("duration");
        if (node == null || !node.isNumber()) {
            return null;
        }
        long seconds = node.asLong();
        return seconds > 0 ? Duration.ofSeconds(seconds) : null;
    }

    private LocalDate releaseDate(JsonNode result) {
        String value = text(result, "release_date");
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            // 只是候选提示，格式不符时丢弃，不影响识别结果
            return null;
        }
    }

    private Double confidence(JsonNode result) {
        JsonNode node = result.get("confidence");
        return node != null && node.isNumber() ? node.asDouble() : null;
    }

    private Map<String, String> externalIds(JsonNode result) {
        Map<String, String> ids = new LinkedHashMap<>();
        putIfPresent(ids, "ITUNES_ID", text(result.path("apple_music"), "id"));
        putIfPresent(ids, "SPOTIFY_ID", text(result.path("spotify"), "id"));
        putIfPresent(ids, "DEEZER_ID", text(result.path("deezer"), "id"));
        putIfPresent(ids, "ISRC", text(result, "isrc"));
        return ids;
    }

    private static void putIfPresent(Map<String, String> target, String key, String value) {
        if (value != null && !value.isBlank()) {
            target.put(key, value);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        return value.isTextual() ? value.asText() : value.asText(null);
    }

    private JsonNode readTree(String body) {
        if (body == null || body.isBlank()) {
            throw ProviderException.of(id(), ProviderErrorCode.TEMPORARY_UNAVAILABLE, "AudD 返回空响应体");
        }
        try {
            JsonNode root = objectMapper.readTree(body);
            if (root == null || !root.isObject()) {
                throw ProviderException.of(id(), ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                        "AudD 响应不是 JSON 对象");
            }
            return root;
        } catch (JsonProcessingException e) {
            throw ProviderException.temporary(id(), "AudD 响应无法解析", e);
        }
    }

    private ProviderException httpError(ProviderErrorCode code, int status) {
        return new ProviderException(id(), code, "AudD 返回 HTTP " + status,
                null, null, status, null, null);
    }
}
