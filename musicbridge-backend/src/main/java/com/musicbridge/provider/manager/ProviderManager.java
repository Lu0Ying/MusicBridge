package com.musicbridge.provider.manager;

import com.musicbridge.common.RequestContext;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.MusicProvider;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.cache.CacheCategory;
import com.musicbridge.provider.cache.CacheEntry;
import com.musicbridge.provider.cache.CacheKeys;
import com.musicbridge.provider.cache.CacheOrigin;
import com.musicbridge.provider.cache.CacheTtlPolicy;
import com.musicbridge.provider.cache.ProviderQueryCache;
import com.musicbridge.provider.cache.SingleFlight;
import com.musicbridge.provider.circuit.CircuitBreaker;
import com.musicbridge.provider.circuit.CircuitBreakerRegistry;
import com.musicbridge.provider.circuit.CircuitState;
import com.musicbridge.provider.download.DownloadProvider;
import com.musicbridge.provider.download.DownloadQuery;
import com.musicbridge.provider.download.DownloadSourceDescriptor;
import com.musicbridge.provider.dto.MetadataRecord;
import com.musicbridge.provider.dto.SourceRef;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.lyrics.LyricLineDTO;
import com.musicbridge.provider.lyrics.LyricsDTO;
import com.musicbridge.provider.lyrics.LyricsKind;
import com.musicbridge.provider.lyrics.LyricsProvider;
import com.musicbridge.provider.lyrics.LyricsQuery;
import com.musicbridge.provider.lyricsdraft.LyricsDraftProvider;
import com.musicbridge.provider.lyricsdraft.LyricsDraftRequest;
import com.musicbridge.provider.lyricsdraft.LyricsDraftResult;
import com.musicbridge.provider.metadata.MetadataProvider;
import com.musicbridge.provider.metadata.MetadataQuery;
import com.musicbridge.provider.observability.CostEstimator;
import com.musicbridge.provider.observability.ProviderCallLog;
import com.musicbridge.provider.observability.ProviderCallLogRecorder;
import com.musicbridge.provider.observability.ProviderCallOutcome;
import com.musicbridge.provider.observability.ProviderUsageStats;
import com.musicbridge.provider.preview.PreviewDescriptor;
import com.musicbridge.provider.preview.PreviewProvider;
import com.musicbridge.provider.preview.PreviewQuery;
import com.musicbridge.provider.preview.PreviewUnavailableReason;
import com.musicbridge.provider.ratelimit.RateLimiterRegistry;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.provider.recognition.RecognitionProvider;
import com.musicbridge.provider.recognition.RecognitionRequest;
import com.musicbridge.provider.recognition.RecognitionResult;
import com.musicbridge.provider.registry.ProviderRegistry;
import com.musicbridge.provider.translation.TranslationProvider;
import com.musicbridge.provider.translation.TranslationRequest;
import com.musicbridge.provider.translation.TranslationResult;
import com.musicbridge.provider.transliteration.TransliterationProvider;
import com.musicbridge.provider.transliteration.TransliterationRequest;
import com.musicbridge.provider.transliteration.TransliterationResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeoutException;

/**
 * ProviderManager：负责选择、重试、降级、熔断、限流、缓存与计量。
 * <p>业务层只调用本类的按能力方法，不出现具体 Provider 分支判断。
 * 选择顺序：supports/能力过滤 → 启用/优先级 → 健康/熔断 → 预算 → 调用（报告 8.7）。</p>
 */
@Component
public class ProviderManager {

    private static final Logger log = LoggerFactory.getLogger(ProviderManager.class);

    private final ProviderRegistry registry;
    private final ProviderProperties properties;
    private final ProviderQueryCache cache;
    private final CacheTtlPolicy cacheTtlPolicy;
    private final SingleFlight singleFlight;
    private final RateLimiterRegistry rateLimiterRegistry;
    private final ProviderCallExecutor callExecutor;
    private final CircuitBreakerRegistry circuitRegistry;
    private final ProviderRuntimeState runtimeState;
    private final ProviderCallLogRecorder callLogRecorder;
    private final ProviderUsageStats usageStats;
    private final CostEstimator costEstimator;
    private final Sleeper sleeper;
    private final Clock clock;

    public ProviderManager(ProviderRegistry registry,
                           ProviderProperties properties,
                           ProviderQueryCache cache,
                           CacheTtlPolicy cacheTtlPolicy,
                           SingleFlight singleFlight,
                           RateLimiterRegistry rateLimiterRegistry,
                           ProviderCallExecutor callExecutor,
                           CircuitBreakerRegistry circuitRegistry,
                           ProviderRuntimeState runtimeState,
                           ProviderCallLogRecorder callLogRecorder,
                           ProviderUsageStats usageStats,
                           CostEstimator costEstimator,
                           Sleeper sleeper,
                           Clock clock) {
        this.registry = registry;
        this.properties = properties;
        this.cache = cache;
        this.cacheTtlPolicy = cacheTtlPolicy;
        this.singleFlight = singleFlight;
        this.rateLimiterRegistry = rateLimiterRegistry;
        this.callExecutor = callExecutor;
        this.circuitRegistry = circuitRegistry;
        this.runtimeState = runtimeState;
        this.callLogRecorder = callLogRecorder;
        this.usageStats = usageStats;
        this.costEstimator = costEstimator;
        this.sleeper = sleeper;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 按能力入口

    public RecognitionResult recognize(RecognitionRequest request, RequestContext ctx) {
        String cacheKey = "recognition:" + request.inputType().name() + ":"
                + CacheKeys.sha256Prefix(RecognitionInputType.RAW_AUDIO == request.inputType()
                ? request.clipId() : request.fingerprint(), 16);
        ProviderTask<RecognitionResult> task = new ProviderTask<>(
                "recognize", ProviderCapability.RECOGNITION, request.inputType().name(),
                provider -> provider instanceof RecognitionProvider recognitionProvider
                        && recognitionProvider.supports(request.inputType()),
                (provider, context) -> ((RecognitionProvider) provider).recognize(request, context),
                RecognitionResult::hasMatch,
                () -> new RecognitionResult(List.of(), "none", clock.instant()),
                cacheKey, CacheCategory.RECOGNITION, 1);
        return execute(task, ctx);
    }

    /**
     * 提交阶段能力预检：判断是否存在符合 inputType、能力与配置条件
     * （启用、未停用/冷却、熔断非 OPEN、静态配置完整）的可用识曲 Provider。
     * <p>只做选路判断，不发起外部调用；返回 false 时提交端点返回 503。</p>
     */
    public boolean hasAvailableRecognitionProvider(RecognitionInputType inputType) {
        ProviderTask<RecognitionResult> probe = new ProviderTask<>(
                "recognition-preflight", ProviderCapability.RECOGNITION, inputType.name(),
                provider -> provider instanceof RecognitionProvider recognitionProvider
                        && recognitionProvider.supports(inputType),
                (provider, context) -> null,
                value -> false,
                () -> null,
                null, null, 1);
        return !selectCandidates(probe, clock.instant()).isEmpty();
    }

    /**
     * 识别不可用原因诊断：若存在已启用但配置不完整（例如缺少 AudD API Key）的 Provider，
     * 返回 PROVIDER_CONFIG_ERROR，便于用户区分"未配置"与一般不可用。
     */
    public String recognitionUnavailableCode(RecognitionInputType inputType) {
        boolean configProblem = false;
        for (MusicProvider provider : registry.candidates(ProviderCapability.RECOGNITION)) {
            if (!(provider instanceof RecognitionProvider recognitionProvider)
                    || !recognitionProvider.supports(inputType)) {
                continue;
            }
            boolean enabled = properties.settingFor(provider.id()).isEnabled();
            boolean configReady = provider.checkConfig().ready();
            if (!configReady) {
                configProblem = true;
                if (enabled) {
                    return "PROVIDER_CONFIG_ERROR";
                }
            } else if (enabled && runtimeState.isDisabled(provider.id())) {
                return "PROVIDER_CONFIG_ERROR";
            }
        }
        return configProblem ? "PROVIDER_CONFIG_ERROR" : null;
    }

    public MetadataRecord lookupMetadata(MetadataQuery query, RequestContext ctx) {
        String cacheKey = "metadata:" + CacheKeys.sha256Prefix(metadataKeySource(query), 16);
        ProviderTask<MetadataRecord> task = new ProviderTask<>(
                "metadata", ProviderCapability.METADATA, null,
                provider -> provider instanceof MetadataProvider,
                (provider, context) -> ((MetadataProvider) provider).lookup(query, context),
                MetadataRecord::hasMatch,
                () -> new MetadataRecord(null, null, List.of(), List.of(), List.of(), null, null),
                cacheKey, CacheCategory.METADATA, 1);
        return execute(task, ctx);
    }

    /**
     * 指定 Provider 的元数据查询：用于多源融合时分别向 MusicBrainz 与 iTunes 取数。
     * <p>仍然走统一编排（启用/优先级/限流/熔断/预算/调用日志/缓存），只是把选路范围
     * 限制在指定 providerId 上，避免为融合另建路由层。</p>
     */
    public MetadataLookup lookupMetadataFrom(String providerId, MetadataQuery query, RequestContext ctx) {
        String cacheKey = "metadata:" + providerId + ":"
                + CacheKeys.sha256Prefix(metadataKeySource(query), 16);
        boolean cached = cache.get(cacheKey).isPresent();
        ProviderTask<MetadataRecord> task = new ProviderTask<>(
                "metadata:" + providerId, ProviderCapability.METADATA, null,
                provider -> provider.id().equals(providerId) && provider instanceof MetadataProvider,
                (provider, context) -> ((MetadataProvider) provider).lookup(query, context),
                MetadataRecord::hasMatch,
                () -> new MetadataRecord(null, null, List.of(), List.of(), List.of(), null, null),
                cacheKey, CacheCategory.METADATA, 1);
        return new MetadataLookup(execute(task, ctx), cached);
    }

    /**
     * 元数据能力预检：是否存在启用且未熔断的 METADATA Provider。
     * <p>不发起外部调用；返回 false 时 enrich 端点返回 503 METADATA_UNAVAILABLE。</p>
     */
    public boolean hasAvailableMetadataProvider() {
        ProviderTask<MetadataRecord> probe = new ProviderTask<>(
                "metadata-preflight", ProviderCapability.METADATA, null,
                provider -> provider instanceof MetadataProvider,
                (provider, context) -> null,
                value -> false,
                () -> null,
                null, null, 1);
        return !selectCandidates(probe, clock.instant()).isEmpty();
    }

    /**
     * 试听描述符查询。
     * <p>不做缓存：试听直链由上游签发且可能过期，缓存会放大"引用可用但直链已失效"的问题；
     * 引用本身由上层 {@code PreviewDescriptorStore} 以 15 分钟 TTL 管理。</p>
     * <p>返回"不可用描述符"属于正常业务结果（由描述符自带的 reason 表达），
     * 只有真实传输失败/限流才抛 {@link ProviderException}。</p>
     */
    public PreviewDescriptor describePreview(PreviewQuery query, RequestContext ctx) {
        ProviderTask<PreviewDescriptor> task = new ProviderTask<>(
                "preview", ProviderCapability.PREVIEW, null,
                provider -> provider instanceof PreviewProvider,
                (provider, context) -> ((PreviewProvider) provider).describe(query, context),
                descriptor -> descriptor != null,
                () -> PreviewDescriptor.unavailable(PreviewUnavailableReason.NO_PREVIEW_FOUND, "NO_PROVIDER_RESULT"),
                null, null, 1);
        return execute(task, ctx);
    }

    /**
     * M6 合法完整下载来源查询：只使用声明 DOWNLOAD 能力的 Provider。
     * <p>Provider 返回空列表表示没有明确许可的可用文件，不伪造来源；结果缓存 1 小时避免重复检索。</p>
     */
    public List<DownloadSourceDescriptor> searchDownloadSources(DownloadQuery query, RequestContext ctx) {
        String cacheKey = "download-search:" + CacheKeys.sha256Prefix(
                query.title() + "|" + String.join(",", query.artists()) + "|" + query.album()
                        + "|" + query.durationMs(), 16);
        ProviderTask<List<DownloadSourceDescriptor>> task = new ProviderTask<>(
                "download-search", ProviderCapability.DOWNLOAD, null,
                provider -> provider instanceof DownloadProvider,
                (provider, context) -> ((DownloadProvider) provider).search(query, context),
                sources -> sources != null && !sources.isEmpty(),
                List::of,
                cacheKey, CacheCategory.SEARCH, 1);
        return execute(task, ctx);
    }

    /** 下载来源能力预检：不发起外部调用 */
    public boolean hasAvailableDownloadProvider() {
        ProviderTask<List<DownloadSourceDescriptor>> probe = new ProviderTask<>(
                "download-preflight", ProviderCapability.DOWNLOAD, null,
                provider -> provider instanceof DownloadProvider,
                (provider, context) -> null,
                value -> false,
                () -> null,
                null, null, 1);
        return !selectCandidates(probe, clock.instant()).isEmpty();
    }

    /**
     * M7 原创歌词草稿生成：只调用指定 Provider，不静默切换模型服务；不使用缓存，避免隐式复用或消耗额度。
     */
    public LyricsDraftResult generateLyricsDraftFrom(String providerId, LyricsDraftRequest request,
                                                     RequestContext ctx) {
        ProviderTask<LyricsDraftResult> task = new ProviderTask<>(
                "lyrics-draft:" + providerId, ProviderCapability.LYRICS_GENERATION, null,
                provider -> provider.id().equals(providerId) && provider instanceof LyricsDraftProvider,
                (provider, context) -> ((LyricsDraftProvider) provider).generate(request, context),
                result -> result != null,
                () -> new LyricsDraftResult("", providerId, null, clock.instant()),
                null, null, 1);
        return execute(task, ctx);
    }

    public LyricsDTO fetchLyrics(LyricsQuery query, RequestContext ctx) {
        CacheCategory category = query.preferSynced() ? CacheCategory.LYRICS_SYNCED : CacheCategory.LYRICS_PLAIN;
        String cacheKey = "lyrics:" + CacheKeys.sha256Prefix(lyricsKeySource(query), 16);
        ProviderTask<LyricsDTO> task = new ProviderTask<>(
                "lyrics", ProviderCapability.LYRICS, null,
                provider -> provider instanceof LyricsProvider,
                (provider, context) -> ((LyricsProvider) provider).fetch(query, context),
                LyricsDTO::hasMatch,
                () -> new LyricsDTO(null, null, LyricsKind.ORIGINAL, query.language(), null,
                        List.<LyricLineDTO>of(), null),
                cacheKey, category, 1);
        return execute(task, ctx);
    }

    public TranslationResult translate(TranslationRequest request, RequestContext ctx) {
        String cacheKey = "translation:" + CacheKeys.sha256Prefix(
                String.join("\n", request.lines()) + "|" + request.sourceLanguage() + "|"
                        + request.targetLanguage() + "|" + request.modelVersion(), 16);
        ProviderTask<TranslationResult> task = new ProviderTask<>(
                "translate", ProviderCapability.TRANSLATION, null,
                provider -> provider instanceof TranslationProvider,
                (provider, context) -> ((TranslationProvider) provider).translate(request, context),
                TranslationResult::hasMatch,
                () -> new TranslationResult(List.of(), request.sourceLanguage(), request.targetLanguage(), "none", null),
                cacheKey, CacheCategory.TRANSLATION, request.lines().size());
        return execute(task, ctx);
    }

    /**
     * 指定翻译 Provider 调用：用户选定 Provider 后不得静默切换到其他 Provider。
     * <p>缓存键显式包含 Provider，切换 Provider 不会复用旧 Provider 的结果。</p>
     */
    public TranslationResult translateFrom(String providerId, TranslationRequest request, RequestContext ctx) {
        String cacheKey = "translation:" + providerId + ":" + CacheKeys.sha256Prefix(
                String.join("\n", request.lines()) + "|" + request.sourceLanguage() + "|"
                        + request.targetLanguage() + "|" + request.modelVersion() + "|" + providerId, 16);
        ProviderTask<TranslationResult> task = new ProviderTask<>(
                "translate:" + providerId, ProviderCapability.TRANSLATION, null,
                provider -> provider.id().equals(providerId) && provider instanceof TranslationProvider,
                (provider, context) -> ((TranslationProvider) provider).translate(request, context),
                TranslationResult::hasMatch,
                () -> new TranslationResult(List.of(), request.sourceLanguage(), request.targetLanguage(),
                        "none", null),
                cacheKey, CacheCategory.TRANSLATION, request.lines().size());
        return execute(task, ctx);
    }

    public TransliterationResult transliterate(TransliterationRequest request, RequestContext ctx) {
        String cacheKey = "transliteration:" + CacheKeys.sha256Prefix(
                String.join("\n", request.lines()) + "|" + request.sourceLanguage() + "|" + request.scheme(), 16);
        ProviderTask<TransliterationResult> task = new ProviderTask<>(
                "transliterate", ProviderCapability.TRANSLITERATION, null,
                provider -> provider instanceof TransliterationProvider,
                (provider, context) -> ((TransliterationProvider) provider).transliterate(request, context),
                TransliterationResult::hasMatch,
                () -> new TransliterationResult(List.of(), request.scheme(), "none", null),
                cacheKey, CacheCategory.TRANSLITERATION, request.lines().size());
        return execute(task, ctx);
    }

    /**
     * 指定音译 Provider 调用：按方案选择实现，缓存键包含 Provider 与方案。
     */
    public TransliterationResult transliterateFrom(String providerId, TransliterationRequest request,
                                                   RequestContext ctx) {
        String cacheKey = "transliteration:" + providerId + ":" + CacheKeys.sha256Prefix(
                String.join("\n", request.lines()) + "|" + request.sourceLanguage() + "|"
                        + request.scheme() + "|" + providerId, 16);
        ProviderTask<TransliterationResult> task = new ProviderTask<>(
                "transliterate:" + providerId, ProviderCapability.TRANSLITERATION, null,
                provider -> provider.id().equals(providerId) && provider instanceof TransliterationProvider,
                (provider, context) -> ((TransliterationProvider) provider).transliterate(request, context),
                TransliterationResult::hasMatch,
                () -> new TransliterationResult(List.of(), request.scheme(), "none", null),
                cacheKey, CacheCategory.TRANSLITERATION, request.lines().size());
        return execute(task, ctx);
    }

    // ---------------------------------------------------------------- 核心编排

    public <T> T execute(ProviderTask<T> task, RequestContext ctx) {
        if (task.cacheKey() == null) {
            return executeSingle(task, ctx);
        }
        // 同一缓存键并发只执行一次，避免缓存击穿造成重复计费调用
        return singleFlight.run(task.cacheKey(), () -> executeSingle(task, ctx));
    }

    private <T> T executeSingle(ProviderTask<T> task, RequestContext ctx) {
        Instant now = clock.instant();
        CacheEntry staleEntry = null;
        if (task.cacheKey() != null) {
            Optional<CacheEntry> cached = cache.get(task.cacheKey());
            if (cached.isPresent()) {
                CacheEntry entry = cached.get();
                if (entry.usableAt(now)) {
                    recordCacheHit(entry, task, ctx, false);
                    return valueOf(entry);
                }
                if (!entry.category().negative() && entry.staleUsableAt(now)) {
                    staleEntry = entry;
                }
            }
        }

        List<MusicProvider> candidates = selectCandidates(task, now);
        if (candidates.isEmpty()) {
            if (staleEntry != null) {
                return returnStale(staleEntry, task, ctx);
            }
            throw ProviderException.of(null, ProviderErrorCode.NO_MATCH,
                    "没有可用 Provider: " + task.operation());
        }

        ProviderException lastError = null;
        T lastEmptyResult = null;
        MusicProvider previousProvider = null;
        List<String> failureTrail = new ArrayList<>();

        for (MusicProvider provider : candidates) {
            boolean switching = previousProvider != null;
            if (switching && !ctx.budget().tryConsumeSwitch()) {
                log.debug("切换预算耗尽，停止降级: trace={}", ctx.traceId());
                break;
            }
            Attempt<T> attempt = attempt(provider, task, ctx,
                    switching ? previousProvider.id() : null, switching ? lastError : null);
            previousProvider = provider;

            if (attempt.error() == null) {
                cacheResult(task, provider, attempt.value());
                return attempt.value();
            }
            lastError = attempt.error();
            failureTrail.add(provider.id() + "=" + lastError.errorCode().name()
                    + (lastError.providerErrorCode() != null ? "(" + lastError.providerErrorCode() + ")" : ""));
            if (lastError.errorCode() == ProviderErrorCode.NO_MATCH && attempt.value() != null) {
                lastEmptyResult = attempt.value();
            }
            handleFailure(provider, lastError);
            if (!shouldSwitch(lastError)) {
                break;
            }
        }

        if (lastEmptyResult != null && task.cacheKey() != null) {
            cacheNegative(task, lastEmptyResult);
        }
        if (staleEntry != null) {
            return returnStale(staleEntry, task, ctx);
        }
        if (lastError == null) {
            throw ProviderException.of(null, ProviderErrorCode.NO_MATCH,
                    "所有 Provider 均无可用结果: " + task.operation());
        }
        if (failureTrail.size() > 1) {
            // 保留前序 Provider 的错误信息，避免后一个 Provider 的错误覆盖完整调用链
            throw new ProviderException(lastError.providerId(), lastError.errorCode(),
                    lastError.getMessage() + "；调用链: " + String.join(" -> ", failureTrail),
                    lastError.permissionScope(), lastError.providerErrorCode(),
                    lastError.httpStatus(), lastError.retryAfter(), lastError.getCause(),
                    lastError.vendorDetail());
        }
        throw lastError;
    }

    /**
     * 诊断：列出支持该输入类型、但当前未参与选路的非 Mock Provider 及安全原因（不泄露凭据）。
     * <p>用于在主 Provider 配额耗尽且无备用可切换时，给出明确的未启用/配置不完整提示。</p>
     */
    public List<String> unavailableRecognitionProviders(RecognitionInputType inputType) {
        return unavailableRecognitionProviders(inputType, null);
    }

    public List<String> unavailableRecognitionProviders(RecognitionInputType inputType,
                                                        String excludeProviderId) {
        Instant now = clock.instant();
        List<String> result = new ArrayList<>();
        for (MusicProvider provider : registry.candidates(ProviderCapability.RECOGNITION)) {
            if (provider.id().startsWith("mock-")
                    || provider.id().equals(excludeProviderId)
                    || !(provider instanceof RecognitionProvider recognitionProvider)
                    || !recognitionProvider.supports(inputType)) {
                continue;
            }
            ProviderProperties.ProviderSetting setting = properties.settingFor(provider.id());
            String reason;
            if (!setting.isEnabled()) {
                reason = "未启用";
            } else if (!provider.checkConfig().ready()) {
                reason = "配置不完整: " + String.join(",", provider.checkConfig().missingItems());
            } else if (runtimeState.isDisabled(provider.id())) {
                reason = "运行时停用";
            } else if (runtimeState.isProviderCoolingDown(provider.id(), now)
                    || runtimeState.isCapabilityCoolingDown(provider.id(), provider.capability(), now)) {
                reason = "冷却中";
            } else if (circuitRegistry.state(provider.id()) == CircuitState.OPEN) {
                reason = "熔断中";
            } else {
                continue;
            }
            result.add(provider.id() + "(" + reason + ")");
        }
        return result;
    }

    /**
     * 选择候选：能力/输入过滤 → 启用与优先级 → 运行时停用/冷却 → 静态配置 → 熔断。
     */
    private List<MusicProvider> selectCandidates(ProviderTask<?> task, Instant now) {
        List<MusicProvider> result = new ArrayList<>();
        for (MusicProvider provider : registry.enabledCandidates(task.capability())) {
            if (!task.providerFilter().test(provider)) {
                continue;
            }
            if (runtimeState.isDisabled(provider.id())) {
                continue;
            }
            if (runtimeState.isProviderCoolingDown(provider.id(), now)
                    || runtimeState.isCapabilityCoolingDown(provider.id(), task.capability(), now)) {
                continue;
            }
            if (circuitRegistry.state(provider.id()) == CircuitState.OPEN) {
                continue;
            }
            if (!provider.checkConfig().ready()) {
                runtimeState.disableProvider(provider.id(),
                        "CONFIG_ERROR: " + provider.checkConfig().missingItems());
                log.error("Provider {} 静态配置不完整，已停用: {}", provider.id(),
                        provider.checkConfig().missingItems());
                continue;
            }
            result.add(provider);
        }
        return result;
    }

    /**
     * 单个 Provider 的重试循环：每次外部调用都计入全局预算并写调用日志。
     */
    private <T> Attempt<T> attempt(MusicProvider provider, ProviderTask<T> task, RequestContext ctx,
                                   String fromProvider, ProviderException previousError) {
        ProviderProperties.ProviderSetting setting = properties.settingFor(provider.id());
        ProviderProperties.ProviderPolicy policy = properties.getPolicy();
        int maxRetries = Math.min(setting.getMaxRetries(), policy.getMaxRetries());

        CircuitBreaker breaker = circuitRegistry.breaker(provider.id());
        if (!breaker.tryAcquire()) {
            ProviderException error = ProviderException.of(provider.id(),
                    ProviderErrorCode.TEMPORARY_UNAVAILABLE, "熔断器打开，跳过该 Provider");
            recordCallLog(provider, task, ctx, 0, null, error, 0, fromProvider, previousError, null, false);
            return new Attempt<>(null, false, error, 0);
        }

        int retry = 0;
        while (true) {
            if (!ctx.budget().tryConsumeCall()) {
                throw new ProviderBudgetExhaustedException("外部调用预算耗尽: trace=" + ctx.traceId());
            }
            if (!rateLimiterRegistry.tryAcquire(provider.id())) {
                Duration cooldown = Duration.ofMillis(policy.getDefaultRetryAfterMs());
                ProviderException error = ProviderException.rateLimited(provider.id(),
                        "本地限流器拒绝调用", cooldown);
                recordCallLog(provider, task, ctx, 0, ProviderCallOutcome.FAILURE, error, retry, fromProvider,
                        previousError, null, false);
                usageStats.recordFailure(provider.id(), 0, BigDecimal.ZERO);
                return new Attempt<>(null, false, error, retry);
            }

            long startNanos = System.nanoTime();
            BigDecimal cost = costEstimator.estimate(provider.id(), task.requestUnits());
            try {
                T value = callExecutor.call(Duration.ofMillis(setting.getTimeoutMs()),
                        () -> task.invocation().apply(provider, ctx));
                long latencyMs = elapsedMs(startNanos);
                boolean matched = task.matchPredicate().test(value);
                ProviderException outcome = matched ? null
                        : ProviderException.noMatch(provider.id(), "Provider 返回空结果");
                recordCallLog(provider, task, ctx, latencyMs,
                        matched ? ProviderCallOutcome.SUCCESS : ProviderCallOutcome.NO_MATCH,
                        outcome, retry, fromProvider, previousError, cost, false);
                usageStats.recordSuccess(provider.id(), latencyMs, cost);
                breaker.onSuccess();
                return new Attempt<>(value, matched, outcome, retry);
            } catch (TimeoutException e) {
                ProviderException error = ProviderException.temporary(provider.id(),
                        "调用超时: " + setting.getTimeoutMs() + "ms", e);
                recordCallLog(provider, task, ctx, elapsedMs(startNanos), ProviderCallOutcome.TIMEOUT, error, retry,
                        fromProvider, previousError, cost, false);
                usageStats.recordFailure(provider.id(), elapsedMs(startNanos), cost);
                if (!canRetry(error, retry, maxRetries)) {
                    return new Attempt<>(null, false, error, retry);
                }
                sleeper.sleep(backoff(error, retry));
                retry++;
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                ProviderException error = cause instanceof ProviderException providerException
                        ? providerException
                        : ProviderException.temporary(provider.id(),
                        "调用异常: " + (cause == null ? e.getMessage() : cause.getMessage()), cause);
                recordCallLog(provider, task, ctx, elapsedMs(startNanos), ProviderCallOutcome.FAILURE, error, retry,
                        fromProvider, previousError, cost, false);
                usageStats.recordFailure(provider.id(), elapsedMs(startNanos), cost);
                if (!canRetry(error, retry, maxRetries)) {
                    return new Attempt<>(null, false, error, retry);
                }
                sleeper.sleep(backoff(error, retry));
                retry++;
            }
        }
    }

    /**
     * 错误处理：停用、能力冷却、配额冷却与熔断计数。
     */
    private void handleFailure(MusicProvider provider, ProviderException error) {
        Instant now = clock.instant();
        ProviderProperties.ProviderPolicy policy = properties.getPolicy();
        switch (error.errorCode()) {
            case CONFIG_ERROR, AUTH_INVALID ->
                    runtimeState.disableProvider(provider.id(), error.errorCode() + ": " + error.getMessage());
            case PERMISSION_DENIED -> {
                if (error.isAccountLevelPermissionDenied()) {
                    runtimeState.disableProvider(provider.id(), "PERMISSION_DENIED(ACCOUNT)");
                } else {
                    runtimeState.cooldownCapability(provider.id(), provider.capability(),
                            now.plusMillis(policy.getCapabilityCooldownMs()));
                }
            }
            case QUOTA_EXCEEDED -> runtimeState.cooldownProvider(provider.id(),
                    now.plusMillis(policy.getQuotaCooldownMs()));
            case RATE_LIMITED -> {
                Duration cooldown = error.retryAfter() != null
                        ? error.retryAfter() : Duration.ofMillis(policy.getDefaultRetryAfterMs());
                runtimeState.cooldownProvider(provider.id(), now.plus(cooldown));
                circuitRegistry.breaker(provider.id()).onFailure();
            }
            case TEMPORARY_UNAVAILABLE -> circuitRegistry.breaker(provider.id()).onFailure();
            default -> {
                // NO_MATCH / UNSUPPORTED_INPUT 不熔断、不停用
            }
        }
    }

    /**
     * 是否允许跨 Provider 降级：仅同输入类型、同能力且授权兼容的 Provider 可切换。
     */
    private boolean shouldSwitch(ProviderException error) {
        return switch (error.errorCode()) {
            case CONFIG_ERROR, AUTH_INVALID -> false;
            case PERMISSION_DENIED -> !error.isAccountLevelPermissionDenied();
            case RATE_LIMITED -> {
                Duration retryAfter = error.retryAfter();
                yield retryAfter != null
                        && retryAfter.toMillis() > properties.getPolicy().getRetryAfterSwitchThresholdMs();
            }
            case QUOTA_EXCEEDED, TEMPORARY_UNAVAILABLE, UNSUPPORTED_INPUT, NO_MATCH -> true;
            // Provider 明确回复的业务错误（订阅/参数/未知码/5xx）：不切换，避免用 Mock 或另一个源伪造结果
            case UPSTREAM_ERROR -> false;
        };
    }

    /**
     * 重试口径：首次请求 1 次；临时故障最多额外重试 3 次；429 只额外重试 1 次。
     * 所有尝试同时受 {@link RequestContext} 的单任务外部调用总预算约束。
     */
    private boolean canRetry(ProviderException error, int retry, int maxRetries) {
        return switch (error.errorCode()) {
            case TEMPORARY_UNAVAILABLE -> retry < maxRetries;
            // maxRetries=0 的 Provider（如 ACRCloud）禁止任何自动重试，避免重复上传计费
            case RATE_LIMITED -> retry == 0 && maxRetries > 0;
            default -> false;
        };
    }

    /**
     * 退避：429 遵守 Retry-After 并加 ≤30% 抖动；5xx 指数退避。
     * 429 只重试一次，由调用方的 retry 计数与 maxRetries 约束。
     */
    private Duration backoff(ProviderException error, int retry) {
        Duration base;
        if (error.errorCode() == ProviderErrorCode.RATE_LIMITED) {
            if (retry > 0) {
                return Duration.ZERO;
            }
            base = error.retryAfter() != null
                    ? error.retryAfter()
                    : Duration.ofMillis(properties.getPolicy().getDefaultRetryAfterMs());
        } else {
            base = Duration.ofMillis(properties.getPolicy().getRetryBaseMs() * (1L << Math.min(retry, 5)));
        }
        long jitterMs = (long) (base.toMillis() * ThreadLocalRandom.current().nextDouble(0.3));
        return base.plusMillis(jitterMs);
    }

    // ---------------------------------------------------------------- 缓存与日志

    private <T> T returnStale(CacheEntry entry, ProviderTask<T> task, RequestContext ctx) {
        recordCacheHit(entry, task, ctx, true);
        return valueOf(entry);
    }

    private <T> void cacheResult(ProviderTask<T> task, MusicProvider provider, T value) {
        if (task.cacheKey() == null || task.cacheCategory() == null) {
            return;
        }
        Instant now = clock.instant();
        Duration ttl = cacheTtlPolicy.ttlFor(task.cacheCategory());
        cache.put(new CacheEntry(task.cacheKey(), task.cacheCategory(), value,
                new SourceRef(provider.id(), null, null, now), now,
                now.plus(ttl), now.plus(ttl).plus(Duration.ofDays(7)),
                CacheOrigin.PROVIDER, false, List.of(), "v1"));
    }

    private <T> void cacheNegative(ProviderTask<T> task, T value) {
        Instant now = clock.instant();
        Duration ttl = cacheTtlPolicy.ttlFor(CacheCategory.NEGATIVE);
        cache.put(new CacheEntry(task.cacheKey(), CacheCategory.NEGATIVE, value,
                new SourceRef("none", null, null, now), now,
                now.plus(ttl), now.plus(ttl), CacheOrigin.PROVIDER, false, List.of(), "v1"));
    }

    private <T> void recordCacheHit(CacheEntry entry, ProviderTask<T> task, RequestContext ctx, boolean stale) {
        String providerId = entry.source() == null ? "cache" : entry.source().provider();
        callLogRecorder.record(new ProviderCallLog(ctx.traceId(), ctx.taskId(), providerId, task.capability(),
                null, task.inputType(), task.requestUnits(), 0, null, null, null, 0,
                null, 0, null, null, stale ? "STALE_CACHE" : null, null, true, clock.instant()));
    }

    private <T> void recordCallLog(MusicProvider provider, ProviderTask<T> task, RequestContext ctx,
                                   long latencyMs, ProviderCallOutcome outcome, ProviderException error,
                                   int retryCount, String fromProvider, ProviderException previousError,
                                   BigDecimal cost, boolean cacheHit) {
        callLogRecorder.record(new ProviderCallLog(
                ctx.traceId(), ctx.taskId(), provider.id(), task.capability(), outcome,
                task.inputType(), task.requestUnits(), outcome == null ? 0 : 1,
                error == null ? null : error.httpStatus(),
                error == null ? null : error.providerErrorCode(),
                error == null ? null : error.errorCode(),
                retryCount,
                error == null ? null : error.retryAfter(),
                latencyMs,
                fromProvider,
                fromProvider == null ? null : provider.id(),
                previousError == null ? null : previousError.errorCode().name(),
                cost,
                cacheHit,
                clock.instant()));
    }

    private long elapsedMs(long startNanos) {
        return Math.max(0, (System.nanoTime() - startNanos) / 1_000_000);
    }

    @SuppressWarnings("unchecked")
    private <T> T valueOf(CacheEntry entry) {
        return (T) entry.value();
    }

    private String metadataKeySource(MetadataQuery query) {
        return String.valueOf(query.recordingMbid()) + "|" + query.workMbid() + "|" + query.releaseMbid()
                + "|" + query.title() + "|" + String.join(",", query.artists()) + "|" + query.country()
                + "|" + query.isrc();
    }

    private String lyricsKeySource(LyricsQuery query) {
        return String.valueOf(query.recordingMbid()) + "|" + query.title() + "|" + query.artist()
                + "|" + query.album() + "|" + query.language() + "|" + query.preferSynced();
    }

    /**
     * 单次手持尝试的结果。
     */
    private record Attempt<T>(T value, boolean matched, ProviderException error, int retryCount) {
    }
}
