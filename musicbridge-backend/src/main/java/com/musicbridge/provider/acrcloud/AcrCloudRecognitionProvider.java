package com.musicbridge.provider.acrcloud;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.common.RequestContext;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.audd.AuddAudioClip;
import com.musicbridge.provider.audd.AuddClipAudioSource;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * ACRCloud 识别适配器：只做请求映射、HTTP 调用与响应归一。
 * <p>复用现有 {@link AuddClipAudioSource}（ClipRepository 归属校验 + STORED 状态 +
 * TempFragmentService 路径解析），不新建片段上传或识别任务链路。
 * 凭据只从配置（环境变量占位）读取；不记录 Access Secret、签名原文、完整请求或响应体。</p>
 */
@Component
public class AcrCloudRecognitionProvider implements RecognitionProvider {

    public static final String PROVIDER_ID = "acrcloud";
    private static final Logger log = LoggerFactory.getLogger(AcrCloudRecognitionProvider.class);

    /** 官方识别 API：接口只分析前 12 秒，建议识别内容小于 12 秒 */
    static final int MAX_AUDIO_SECONDS = 12;
    /** 官方识别 API 示例契约：上传文件 < 1 MB */
    static final int MAX_AUDIO_BYTES = 1024 * 1024;

    private static final RecognitionCapabilities CAPABILITIES = new DefaultRecognitionCapabilities(
            Set.of(RecognitionInputType.RAW_AUDIO), false, false, false);

    private final ProviderProperties properties;
    private final AcrCloudApiClient apiClient;
    private final AuddClipAudioSource audioSource;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public AcrCloudRecognitionProvider(ProviderProperties properties,
                                       AcrCloudApiClient apiClient,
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
            throw ProviderException.unsupportedInput(id(), "ACRCloud 仅支持 RAW_AUDIO");
        }
        if (request.clipId() == null || request.clipId().isBlank()) {
            throw ProviderException.unsupportedInput(id(), "RAW_AUDIO 缺少 clipId");
        }
        ProviderProperties.ProviderSetting setting = properties.settingFor(PROVIDER_ID);
        String accessKey = setting.getApiKey();
        String accessSecret = setting.getAccessSecret();
        String host = setting.getBaseUrl();
        if (isBlank(accessKey) || isBlank(accessSecret) || isBlank(host)) {
            throw ProviderException.of(id(), ProviderErrorCode.CONFIG_ERROR, "ACRCloud 凭据或 Host 不完整");
        }

        String userId = ctx == null ? null : ctx.userId();
        AuddAudioClip clip = audioSource.load(userId, request.clipId())
                .orElseThrow(() -> ProviderException.unsupportedInput(id(), "片段不存在、已过期或不可读"));
        long durationMs = request.audioDuration() != null
                ? request.audioDuration().toMillis() : clip.durationMs();
        if (durationMs > MAX_AUDIO_SECONDS * 1000L) {
            throw ProviderException.unsupportedInput(id(),
                    "ACRCloud 识别接口仅分析前 " + MAX_AUDIO_SECONDS + " 秒，片段时长超限");
        }
        if (clip.bytes() == null || clip.bytes().length >= MAX_AUDIO_BYTES) {
            throw ProviderException.unsupportedInput(id(), "ACRCloud 音频文件须小于 1 MB");
        }

        AcrCloudApiResponse response;
        try {
            response = apiClient.upload(accessKey.trim(), accessSecret.trim(),
                    clip.fileName(), clip.contentType(), clip.bytes());
        } catch (ProviderException e) {
            throw e;
        } catch (org.springframework.web.client.ResourceAccessException e) {
            boolean timeout = hasTimeout(e);
            throw new ProviderException(id(), ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                    timeout ? "ACRCloud 请求超时" : "ACRCloud 网络不可达", null,
                    timeout ? "TIMEOUT" : "NETWORK_ERROR", null, null, e);
        } catch (RuntimeException e) {
            throw new ProviderException(id(), ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                    "ACRCloud 调用异常", null, "NETWORK_ERROR", null, null, e);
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
        ProviderProperties.ProviderSetting setting = properties.settingFor(PROVIDER_ID);
        List<String> missing = new ArrayList<>();
        if (isBlank(setting.getApiKey())) {
            missing.add("access-key");
        }
        if (isBlank(setting.getAccessSecret())) {
            missing.add("access-secret");
        }
        if (isBlank(setting.getBaseUrl())) {
            missing.add("host");
        }
        return missing.isEmpty()
                ? ProviderConfigStatus.ok()
                : ProviderConfigStatus.missing(missing.toArray(String[]::new));
    }

    @Override
    public ProviderHealth probeHealth() {
        // 主动探测会产生真实计费，默认不实现，仅返回未探测状态
        return ProviderHealth.unknown("ACRCloud 主动探测未启用，避免产生计费调用");
    }

    // ---------------------------------------------------------------- 响应归一

    private RecognitionResult parse(AcrCloudApiResponse response) {
        int status = response.statusCode();
        JsonNode root = parseOptionalTree(response.body());
        if (status < 200 || status >= 300) {
            throw httpStatusError(status, response.retryAfter());
        }
        if (root == null) {
            throw new ProviderException(id(), ProviderErrorCode.UPSTREAM_ERROR,
                    "ACRCloud 响应为空或不是合法 JSON", null, "INVALID_RESPONSE", status, null, null,
                    "响应为空或不是合法 JSON");
        }
        JsonNode statusNode = root.path("status");
        // 三元表达式混合 int 与 Integer 会触发自动拆箱导致 NPE，两侧都显式保持 Integer
        Integer code = statusNode.isNumber()
                ? Integer.valueOf(statusNode.asInt()) : parseInt(statusNode.path("code").asText(""));
        if (code == null) {
            throw new ProviderException(id(), ProviderErrorCode.UPSTREAM_ERROR,
                    "ACRCloud 响应缺少有效 status.code", null, "INVALID_RESPONSE", status, null, null,
                    "响应缺少有效 status.code");
        }
        String rawCode = Integer.toString(code);
        String detail = safeErrorMessage(text(statusNode, "msg"));

        return switch (code) {
            case 0 -> successResult(root.path("metadata").path("music"));
            // 官方 1001：请求成功但无匹配，正常的 NO_MATCH 语义，不伪造候选
            case 1001 -> emptyResult();
            // 1011 未授权 / 3001 缺少或无效 Access Key：停用 Provider，不重试、不切换
            case 1011, 3001 -> throw acrCloudError(ProviderErrorCode.AUTH_INVALID, rawCode, detail, status);
            // 3003 超出额度：冷却并允许切换备用 Provider
            case 3003 -> throw acrCloudError(ProviderErrorCode.QUOTA_EXCEEDED, rawCode, detail, status);
            // 3000 HTTP 错误：临时故障，允许切换（max-retries=0 保证不重复上传）
            case 3000 -> throw acrCloudError(ProviderErrorCode.TEMPORARY_UNAVAILABLE, rawCode, detail, status);
            default -> throw acrCloudError(ProviderErrorCode.UPSTREAM_ERROR, rawCode, detail, status);
        };
    }

    private ProviderException acrCloudError(ProviderErrorCode category, String rawCode,
                                            String detail, int httpStatus) {
        String message = "ACRCloud 返回业务错误 " + rawCode + (detail.isEmpty() ? "" : "：" + detail);
        // 只记录脱敏后的原始错误码与供应商说明，不记录密钥、签名、请求或响应原文
        log.warn("ACRCloud 业务错误 code={} detail={}", rawCode, detail);
        return new ProviderException(id(), category, message, null, rawCode, httpStatus, null, null, detail);
    }

    private ProviderException httpStatusError(int status, Duration retryAfter) {
        String providerCode = "HTTP_" + status;
        ProviderErrorCode mapped = switch (status) {
            case 401 -> ProviderErrorCode.AUTH_INVALID;
            case 402 -> ProviderErrorCode.QUOTA_EXCEEDED;
            case 429 -> ProviderErrorCode.RATE_LIMITED;
            case 400, 413, 415 -> ProviderErrorCode.UNSUPPORTED_INPUT;
            default -> status >= 500 ? ProviderErrorCode.TEMPORARY_UNAVAILABLE
                    : ProviderErrorCode.UPSTREAM_ERROR;
        };
        String message = status >= 500
                ? "ACRCloud 返回 HTTP " + status + "，为避免重复计费不自动重试"
                : "ACRCloud 返回 HTTP " + status;
        return new ProviderException(id(), mapped, message, null, providerCode, status,
                status == 429 ? retryAfter : null, null);
    }

    private RecognitionResult successResult(JsonNode music) {
        if (music == null || !music.isArray() || music.isEmpty()) {
            return emptyResult();
        }
        List<RecognitionCandidate> candidates = new ArrayList<>();
        for (JsonNode item : music) {
            String title = text(item, "title");
            if (isBlank(title)) {
                continue;
            }
            candidates.add(new RecognitionCandidate(
                    title,
                    artists(item),
                    text(item.path("album"), "name"),
                    duration(item),
                    releaseDate(item),
                    score(item),
                    externalIds(item),
                    null));
            if (candidates.size() >= 5) {
                break;
            }
        }
        return candidates.isEmpty() ? emptyResult() : new RecognitionResult(candidates, id(), clock.instant());
    }

    private RecognitionResult emptyResult() {
        return new RecognitionResult(List.of(), id(), clock.instant());
    }

    private List<String> artists(JsonNode item) {
        JsonNode array = item.get("artists");
        if (array == null || !array.isArray()) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        array.forEach(node -> {
            String name = node.isTextual() ? node.asText() : text(node, "name");
            if (!isBlank(name)) {
                values.add(name);
            }
        });
        return values;
    }

    private Duration duration(JsonNode item) {
        JsonNode node = item.get("duration_ms");
        if (node == null || !node.isNumber()) {
            return null;
        }
        long millis = node.asLong();
        return millis > 0 ? Duration.ofMillis(millis) : null;
    }

    private LocalDate releaseDate(JsonNode item) {
        String value = text(item, "release_date");
        if (isBlank(value)) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            // 只是候选提示，格式不符时丢弃，不影响识别结果
            return null;
        }
    }

    /** ACRCloud score 是供应商匹配分（0–100），归一化到候选字段 0–1 约束；不是统计校准概率 */
    private Double score(JsonNode item) {
        JsonNode node = item.get("score");
        if (node == null || !node.isNumber()) {
            return null;
        }
        double value = node.asDouble() / 100d;
        if (Double.isNaN(value)) {
            return null;
        }
        return Math.max(0d, Math.min(1d, value));
    }

    private Map<String, String> externalIds(JsonNode item) {
        Map<String, String> ids = new LinkedHashMap<>();
        putIfPresent(ids, "ACRCLOUD_ACRID", text(item, "acrid"));
        JsonNode external = item.path("external_ids");
        JsonNode isrc = external.get("isrc");
        String isrcValue = isrc == null ? null
                : isrc.isArray() && !isrc.isEmpty() ? isrc.get(0).asText(null) : isrc.asText(null);
        putIfPresent(ids, "ISRC", isrcValue);
        return ids;
    }

    private static void putIfPresent(Map<String, String> target, String key, String value) {
        if (!isBlank(value)) {
            target.put(key, value.trim());
        }
    }

    private static Integer parseInt(String raw) {
        if (isBlank(raw)) {
            return null;
        }
        try {
            return (int) Double.parseDouble(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 只保留安全可展示的错误描述：去控制字符、脱敏长串、限长 */
    private static String safeErrorMessage(String raw) {
        if (isBlank(raw)) {
            return "";
        }
        String cleaned = raw.replaceAll("[\\p{Cntrl}]+", " ")
                .replaceAll("[A-Za-z0-9_-]{24,}", "[已脱敏]")
                .trim();
        return cleaned.length() > 160 ? cleaned.substring(0, 160) + "…" : cleaned;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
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
