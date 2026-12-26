package com.musicbridge.preview;

import com.musicbridge.common.RequestContext;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.preview.PreviewDescriptor;
import com.musicbridge.provider.preview.PreviewQuery;
import com.musicbridge.recognition.CandidateAccessService;
import com.musicbridge.recognition.CandidateContext;
import com.musicbridge.recognition.RecognitionCandidateRecord;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * 试听能力查询：合规开关 → 引用复用 → Provider 仲裁 → GET 可用性验证 → 写入短期引用。
 * <p>任何环节都不接收客户端传入的 URL；{@code streamUrl} 恒为后端相对路径，
 * 第三方直链只存在于进程内的描述符里。</p>
 */
@Service
public class PreviewService {

    /** 当前唯一试听来源；接入第二家时应在描述符上补 source 字段，而不是在这里猜 */
    private static final String SOURCE = "ITUNES";
    private static final int MAX_EXTERNAL_CALLS = 2;
    private static final int MAX_SWITCHES = 1;
    private static final int DEFAULT_RETRY_AFTER_SECONDS = 30;

    private final CandidateAccessService accessService;
    private final ProviderManager providerManager;
    private final PreviewDescriptorStore store;
    private final PreviewCompliance compliance;
    private final PreviewUpstreamClient upstreamClient;
    private final Clock clock;

    public PreviewService(CandidateAccessService accessService,
                          ProviderManager providerManager,
                          PreviewDescriptorStore store,
                          PreviewCompliance compliance,
                          PreviewUpstreamClient upstreamClient,
                          Clock clock) {
        this.accessService = accessService;
        this.providerManager = providerManager;
        this.store = store;
        this.compliance = compliance;
        this.upstreamClient = upstreamClient;
        this.clock = clock;
    }

    public PreviewAvailability describe(String userId, String recognitionId, String candidateId) {
        CandidateContext context = accessService.require(userId, recognitionId, candidateId);

        // 合规能力优先于任何上游调用：条件未确认时不查、不缓存、不代理
        if (!compliance.streamingAllowed()) {
            return PreviewAvailability.unavailable("TERMS_UNVERIFIED", compliance.unverifiedDetail(), null);
        }

        StoredPreview stored = store.find(candidateId).orElse(null);
        if (stored != null) {
            return streaming(stored, recognitionId, candidateId);
        }

        PreviewDescriptor descriptor;
        try {
            descriptor = providerManager.describePreview(query(context.candidate()),
                    RequestContext.withTask(context.task().id(), userId, MAX_EXTERNAL_CALLS, MAX_SWITCHES));
        } catch (ProviderException e) {
            return fromFailure(e);
        }

        if (!descriptor.available()) {
            String reason = descriptor.reason() == null ? "NO_PREVIEW_FOUND" : descriptor.reason().name();
            return PreviewAvailability.unavailable(reason, descriptor.detail(), null);
        }

        // 契约 R5：以 GET 首字节可达为准，HEAD 200 只说明 HTTP 可达，不能当作可播放
        if (!upstreamClient.probe(descriptor.sourceUrl())) {
            return PreviewAvailability.unavailable("PROVIDER_UNREACHABLE", "试听直链 GET 探测失败", null);
        }

        Instant expiresAt = store.put(candidateId, descriptor);
        return streaming(new StoredPreview(descriptor, expiresAt), recognitionId, candidateId);
    }

    private PreviewAvailability streaming(StoredPreview stored, String recognitionId, String candidateId) {
        PreviewDescriptor descriptor = stored.descriptor();
        String streamUrl = "/api/v1/recognitions/" + recognitionId + "/candidates/" + candidateId
                + "/preview/stream";
        return PreviewAvailability.streaming(SOURCE, descriptor.region(), descriptor.durationSeconds(),
                descriptor.mimeType(), streamUrl, stored.expiresAt());
    }

    /** 上游失败也按"正常业务结果"表达，靠 reason 区分，不用 4xx/5xx；曲库试听共用同一映射 */
    static PreviewAvailability fromFailure(ProviderException exception) {
        return switch (exception.errorCode()) {
            case RATE_LIMITED, QUOTA_EXCEEDED -> PreviewAvailability.unavailable("UPSTREAM_LIMITED",
                    "试听来源限流", retryAfterSeconds(exception.retryAfter()));
            case NO_MATCH -> PreviewAvailability.unavailable("NO_PREVIEW_FOUND", "未找到可用试听", null);
            default -> {
                String providerCode = exception.providerErrorCode();
                if ("TIMEOUT".equals(providerCode)) {
                    yield PreviewAvailability.unavailableWithError("PROVIDER_UNREACHABLE",
                            "试听来源响应超时", null,
                            com.musicbridge.error.UserError.fromCode("PREVIEW_TIMEOUT",
                                    "试听来源响应超时", "preview", null));
                }
                if ("NETWORK_ERROR".equals(providerCode)) {
                    yield PreviewAvailability.unavailableWithError("PROVIDER_UNREACHABLE",
                            "试听来源网络不可达", null,
                            com.musicbridge.error.UserError.fromCode("PREVIEW_UPSTREAM_FAILED",
                                    "试听来源网络不可达", "preview", null));
                }
                yield PreviewAvailability.unavailable("PROVIDER_UNREACHABLE", "试听来源暂不可用", null);
            }
        };
    }

    static Integer retryAfterSeconds(Duration retryAfter) {
        if (retryAfter == null || retryAfter.isNegative() || retryAfter.isZero()) {
            return DEFAULT_RETRY_AFTER_SECONDS;
        }
        return (int) Math.max(1, retryAfter.toSeconds());
    }

    private PreviewQuery query(RecognitionCandidateRecord candidate) {
        Map<String, String> externalIds = candidate.externalIds() == null ? Map.of() : candidate.externalIds();
        return new PreviewQuery(candidate.title(), candidate.artists(), candidate.album(),
                candidate.durationMs(), externalIds.get("ISRC"));
    }
}
