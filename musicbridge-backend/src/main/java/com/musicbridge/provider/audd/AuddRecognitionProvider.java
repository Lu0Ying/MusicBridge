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
        JsonNode root = parseOptionalTree(response.body());
        String auddStatus = root == null ? null : root.path("status").asText("");

        // AudD 标准接口常以 HTTP 200 + status:"error" 返回业务错误，优先按 error_code 精确分类
        if ("error".equals(auddStatus)) {
            throw auddError(root.path("error"), status);
        }
        if (status < 200 || status >= 300) {
            throw httpStatusError(status, response.retryAfter());
        }
        if (root == null) {
            throw ProviderException.of(id(), ProviderErrorCode.UPSTREAM_ERROR, "AudD 响应为空或不是合法 JSON");
        }
        if ("success".equals(auddStatus)) {
            return successResult(root.get("result"));
        }
        throw ProviderException.of(id(), ProviderErrorCode.UPSTREAM_ERROR, "AudD 响应缺少有效 status");
    }

    private ProviderException auddError(JsonNode errorNode, int httpStatus) {
        String rawCode = text(errorNode, "error_code");
        String candidate = rawCode == null || rawCode.isBlank()
                ? (httpStatus >= 500 ? "HTTP_" + httpStatus : "UNKNOWN")
                : rawCode.trim().replaceAll("[\\p{Cntrl}]+", "");
        String code = candidate.length() > 64 ? candidate.substring(0, 64) : candidate;
        String detail = safeErrorMessage(text(errorNode, "error_message"));
        String message = "AudD 返回业务错误 " + code + (detail.isEmpty() ? "" : "：" + detail);
        ProviderErrorCode mapped = switch (code) {
            // 鉴权：停用 Provider，不重试、不切换
            case "900", "901", "903" -> ProviderErrorCode.AUTH_INVALID;
            // 配额：冷却，不重试
            case "902" -> ProviderErrorCode.QUOTA_EXCEEDED;
            // 仅官方明确可退避重试的内部错误 19，受 ProviderSetting.maxRetries 限制
            case "19" -> ProviderErrorCode.TEMPORARY_UNAVAILABLE;
            // 音频无效/超长/无法指纹化：不重试
            case "300", "400", "500" -> ProviderErrorCode.UNSUPPORTED_INPUT;
            // 904/905 订阅、600/601/602 与 700/701/702 请求、610/611 流限额、
            // 100/1000 未知服务错误及未收录的错误码：明确标记，不伪装成可重试临时故障
            default -> ProviderErrorCode.UPSTREAM_ERROR;
        };
        return new ProviderException(id(), mapped, message, null, code, httpStatus, null, null);
    }

    private ProviderException httpStatusError(int status, Duration retryAfter) {
        String providerCode = "HTTP_" + status;
        if (status == 429) {
            return new ProviderException(id(), ProviderErrorCode.RATE_LIMITED,
                    "AudD 返回 429 限流", null, providerCode, status, retryAfter, null);
        }
        ProviderErrorCode mapped = switch (status) {
            case 401 -> ProviderErrorCode.AUTH_INVALID;
            case 402 -> ProviderErrorCode.QUOTA_EXCEEDED;
            case 403 -> ProviderErrorCode.PERMISSION_DENIED;
            case 400, 413, 415, 422 -> ProviderErrorCode.UNSUPPORTED_INPUT;
            case 404 -> ProviderErrorCode.CONFIG_ERROR;
            // 5xx 与其他非 2xx：上传可能已被计费，不自动重复上传
            default -> ProviderErrorCode.UPSTREAM_ERROR;
        };
        String message = status >= 500
                ? "AudD 返回 HTTP " + status + "，为避免重复计费不自动重试"
                : "AudD 返回 HTTP " + status;
        return new ProviderException(id(), mapped, message, null, providerCode, status, null, null);
    }

    /** 只保留安全可展示的错误描述：去控制字符、脱敏长串、限长，不记录完整响应体或令牌 */
    private static String safeErrorMessage(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String cleaned = raw.replaceAll("[\\p{Cntrl}]+", " ")
                .replaceAll("[A-Za-z0-9_-]{24,}", "[已脱敏]")
                .trim();
        return cleaned.length() > 160 ? cleaned.substring(0, 160) + "…" : cleaned;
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

    private JsonNode parseOptionalTree(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(body);
            return root != null && root.isObject() ? root : null;
        } catch (JsonProcessingException e) {
            return null;
        }
    }
}
