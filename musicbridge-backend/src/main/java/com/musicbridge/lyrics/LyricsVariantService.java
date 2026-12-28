package com.musicbridge.lyrics;

import com.musicbridge.common.RequestContext;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.library.LibraryRepository;
import com.musicbridge.error.UserError;
import com.musicbridge.provider.dto.SourceRef;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.lyrics.LyricLineDTO;
import com.musicbridge.provider.manager.ProviderBudgetExhaustedException;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.translation.TranslationRequest;
import com.musicbridge.provider.translation.TranslationResult;
import com.musicbridge.provider.transliteration.TransliterationRequest;
import com.musicbridge.provider.transliteration.TransliterationResult;
import com.musicbridge.provider.transliteration.TransliterationScheme;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.settings.SettingsRepository;
import com.musicbridge.settings.UserSettingRecord;
import com.musicbridge.web.InvalidRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 歌词翻译与音译服务：
 * <ul>
 *   <li>原歌词始终保留在 kind=ORIGINAL；翻译/音译独立保存在 TRANSLATION/TRANSLITERATION；</li>
 *   <li>逐行对齐：变体行沿用原文 lineNo 与时间戳，普通歌词按非空文本行建立行号；</li>
 *   <li>缓存按 (recording, kind, language, provider) 隔离；已有结果优先读取不重复调用；</li>
 *   <li>用户手动选择 Provider，翻译不静默在 Argos/DeepL 间切换；Mock 结果拒绝保存。</li>
 * </ul>
 */
@Service
public class LyricsVariantService {

    private static final Logger log = LoggerFactory.getLogger(LyricsVariantService.class);
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final String KIND_TRANSLATION = "TRANSLATION";
    private static final String KIND_TRANSLITERATION = "TRANSLITERATION";
    private static final String PROVIDER_ARGOS = "argos";
    private static final String PROVIDER_DEEPL = "deepl";
    private static final String PROVIDER_TRANSLITERATION = "icu4j";
    private static final String PROVIDER_LOCAL_SCRIPT = "local-script";
    private static final String DEFAULT_TRANSLATION_PROVIDER = PROVIDER_ARGOS;
    private static final String DEFAULT_TRANSLATION_LANGUAGE = "zh-CN";
    private static final String MODEL_VERSION = "m5-v1";
    private static final int MAX_LANGUAGE_LENGTH = 16;
    private static final int MAX_EXTERNAL_CALLS = 3;
    private static final int MAX_SWITCHES = 1;
    private static final int DEFAULT_RETRY_AFTER_SECONDS = 30;

    private final LibraryRepository libraryRepository;
    private final ProviderManager providerManager;
    private final LyricsStore lyricsStore;
    private final SettingsRepository settingsRepository;
    private final ProviderProperties providerProperties;

    public LyricsVariantService(LibraryRepository libraryRepository,
                                ProviderManager providerManager,
                                LyricsStore lyricsStore,
                                SettingsRepository settingsRepository,
                                ProviderProperties providerProperties) {
        this.libraryRepository = libraryRepository;
        this.providerManager = providerManager;
        this.lyricsStore = lyricsStore;
        this.settingsRepository = settingsRepository;
        this.providerProperties = providerProperties;
    }

    public LyricsVariantView translate(String userId, String recordingId, String targetLanguageParam) {
        String id = requireUuid(recordingId);
        requireOwnership(userId, id);
        UserSettingRecord setting = loadSetting(userId);
        String provider = resolveTranslationProvider(setting);
        String targetLanguage = resolveTargetLanguage(targetLanguageParam, setting.translationLanguage());
        StoredLyrics original = lyricsStore.find(id).orElse(null);
        if (original == null) {
            return LyricsVariantView.unavailable(id, KIND_TRANSLATION, targetLanguage, provider, null,
                    "LYRICS_NOT_AVAILABLE", "请先获取原歌词", null);
        }
        List<LyricLineDTO> sourceLines = logicalLines(original);
        if (sourceLines.isEmpty()) {
            return LyricsVariantView.unavailable(id, KIND_TRANSLATION, targetLanguage, provider, null,
                    "LYRICS_NOT_AVAILABLE", "原歌词为空，无法翻译", null);
        }
        String sourceLanguage = resolveSourceLanguage(original, sourceLines);
        String effectiveProvider = effectiveTranslationProvider(sourceLanguage, targetLanguage, provider);
        OptionalVariant cached = cachedVariant(original, KIND_TRANSLATION, targetLanguage,
                effectiveProvider, null, sourceLines);
        if (cached.view() != null) {
            return cached.view();
        }
        String providerProblem = translationProviderProblem(effectiveProvider);
        if (providerProblem != null) {
            String reason = PROVIDER_DEEPL.equals(effectiveProvider) && "API_KEY_MISSING".equals(providerProblem)
                    ? "API_KEY_MISSING" : "PROVIDER_DISABLED";
            String detail = PROVIDER_DEEPL.equals(effectiveProvider) && "API_KEY_MISSING".equals(providerProblem)
                    ? "DeepL 未配置 API Key，请在设置中填写" : "翻译 Provider 未启用: " + effectiveProvider;
            return LyricsVariantView.unavailable(id, KIND_TRANSLATION, targetLanguage, effectiveProvider, null,
                    reason, detail, null);
        }
        if (sameLanguage(sourceLanguage, targetLanguage)) {
            return LyricsVariantView.unavailable(id, KIND_TRANSLATION, targetLanguage, effectiveProvider, null,
                    "SAME_LANGUAGE", "歌词已是目标语言，无需翻译", null);
        }
        TranslationResult result;
        if (PROVIDER_LOCAL_SCRIPT.equals(effectiveProvider)) {
            // DeepL 的 ZH → ZH-HANS 会原样返回繁体，繁简转换在本地确定性完成，不发起外部调用
            List<String> simplified = sourceLines.stream()
                    .map((LyricLineDTO line) -> ChineseScriptConverter.toSimplified(line.text())).toList();
            result = new TranslationResult(simplified, sourceLanguage, targetLanguage,
                    PROVIDER_LOCAL_SCRIPT,
                    new SourceRef(PROVIDER_LOCAL_SCRIPT, null, "LOCAL_SCRIPT", java.time.Instant.now()));
        } else {
            List<String> texts = sourceLines.stream().map(LyricLineDTO::text).toList();
            try {
                result = providerManager.translateFrom(effectiveProvider,
                        new TranslationRequest(texts, sourceLanguage, targetLanguage, MODEL_VERSION),
                        RequestContext.withBudget(userId, MAX_EXTERNAL_CALLS, MAX_SWITCHES));
            } catch (ProviderException e) {
                return mapTranslationFailure(id, targetLanguage, effectiveProvider, e);
            } catch (ProviderBudgetExhaustedException e) {
                return LyricsVariantView.unavailable(id, KIND_TRANSLATION, targetLanguage, effectiveProvider, null,
                        "UPSTREAM_LIMITED", "外部调用预算耗尽", DEFAULT_RETRY_AFTER_SECONDS);
            }
        }
        if (result == null || result.lines().size() != sourceLines.size()) {
            return LyricsVariantView.unavailable(id, KIND_TRANSLATION, targetLanguage, effectiveProvider, null,
                    "PROVIDER_UNAVAILABLE", "翻译结果行数不一致", null);
        }
        String resultProvider = sourceProvider(result.providerId(), result.source());
        if (isMockProvider(resultProvider)) {
            return LyricsVariantView.unavailable(id, KIND_TRANSLATION, targetLanguage, effectiveProvider, null,
                    "MOCK_RESULT_NOT_USABLE", "示例翻译不可用，不作为正式结果保存", null);
        }
        VariantLines built = buildLines(sourceLines, result.lines());
        if (built.lines().isEmpty()) {
            return LyricsVariantView.unavailable(id, KIND_TRANSLATION, targetLanguage, effectiveProvider, null,
                    "TRANSLATION_FAILED", "所有歌词行翻译失败", null);
        }
        String plainText = joinTexts(built.lines());
        boolean persisted = true;
        UserError persistenceError = null;
        try {
            var saved = lyricsStore.saveVariant(id, original.lyricsId(), KIND_TRANSLATION,
                    targetLanguage, effectiveProvider, plainText, built.lines());
            if (saved.isEmpty()) {
                persisted = false;
                persistenceError = UserError.fromCode("VARIANT_PERSIST_FAILED",
                        "翻译结果已生成，但保存到本地失败，本次仍可查看", "lyrics", null);
            }
        } catch (RuntimeException e) {
            persisted = false;
            persistenceError = UserError.fromCode("VARIANT_PERSIST_FAILED",
                    "翻译结果已生成，但保存到本地失败，本次仍可查看", "lyrics", null);
            log.warn("翻译结果持久化失败 recordingId={} provider={} errorType={}", id, effectiveProvider,
                    e.getClass().getSimpleName());
        }
        return LyricsVariantView.availableWithPersistence(id, KIND_TRANSLATION, targetLanguage,
                effectiveProvider, null, original.lyricsId(), plainText, built.synced(), built.lines(),
                built.partial(), built.failedLineNos(), false, persisted, persistenceError);
    }

    public LyricsVariantView transliterate(String userId, String recordingId) {
        String id = requireUuid(recordingId);
        requireOwnership(userId, id);
        StoredLyrics original = lyricsStore.find(id).orElse(null);
        if (original == null) {
            return LyricsVariantView.unavailable(id, KIND_TRANSLITERATION, null, PROVIDER_TRANSLITERATION,
                    null, "LYRICS_NOT_AVAILABLE", "请先获取原歌词", null);
        }
        List<LyricLineDTO> sourceLines = logicalLines(original);
        if (sourceLines.isEmpty()) {
            return LyricsVariantView.unavailable(id, KIND_TRANSLITERATION, null, PROVIDER_TRANSLITERATION,
                    null, "LYRICS_NOT_AVAILABLE", "原歌词为空，无法音译", null);
        }
        TransliterationScheme scheme = resolveScheme(sourceLines);
        if (scheme == null) {
            return LyricsVariantView.unavailable(id, KIND_TRANSLITERATION, null, PROVIDER_TRANSLITERATION,
                    null, "TRANSLITERATION_UNSUPPORTED", "当前歌词语言不支持音译（仅支持中文拼音与日文罗马音）",
                    null);
        }
        String sourceLanguage = resolveSourceLanguage(original, sourceLines);
        OptionalVariant cached = cachedVariant(original, KIND_TRANSLITERATION, sourceLanguage,
                PROVIDER_TRANSLITERATION, scheme.name(), sourceLines);
        if (cached.view() != null) {
            return cached.view();
        }
        if (!providerProperties.settingFor(PROVIDER_TRANSLITERATION).isEnabled()) {
            return LyricsVariantView.unavailable(id, KIND_TRANSLITERATION, sourceLanguage,
                    PROVIDER_TRANSLITERATION, scheme.name(), "PROVIDER_DISABLED", "音译 Provider 未启用", null);
        }
        List<String> texts = sourceLines.stream().map(LyricLineDTO::text).toList();
        TransliterationResult result;
        try {
            result = providerManager.transliterateFrom(PROVIDER_TRANSLITERATION,
                    new TransliterationRequest(texts, sourceLanguage, scheme),
                    RequestContext.withBudget(userId, MAX_EXTERNAL_CALLS, MAX_SWITCHES));
        } catch (ProviderException e) {
            return mapTransliterationFailure(id, sourceLanguage, scheme, e);
        } catch (ProviderBudgetExhaustedException e) {
            return LyricsVariantView.unavailable(id, KIND_TRANSLITERATION, sourceLanguage,
                    PROVIDER_TRANSLITERATION, scheme.name(), "UPSTREAM_LIMITED", "外部调用预算耗尽",
                    DEFAULT_RETRY_AFTER_SECONDS);
        }
        if (result == null || result.lines().size() != sourceLines.size()) {
            return LyricsVariantView.unavailable(id, KIND_TRANSLITERATION, sourceLanguage,
                    PROVIDER_TRANSLITERATION, scheme.name(), "PROVIDER_UNAVAILABLE", "音译结果行数不一致", null);
        }
        String resultProvider = sourceProvider(result.providerId(), result.source());
        if (isMockProvider(resultProvider)) {
            return LyricsVariantView.unavailable(id, KIND_TRANSLITERATION, sourceLanguage,
                    PROVIDER_TRANSLITERATION, scheme.name(), "MOCK_RESULT_NOT_USABLE",
                    "示例音译不可用，不作为正式结果保存", null);
        }
        VariantLines built = buildLines(sourceLines, result.lines());
        if (built.lines().isEmpty()) {
            return LyricsVariantView.unavailable(id, KIND_TRANSLITERATION, sourceLanguage,
                    PROVIDER_TRANSLITERATION, scheme.name(), "TRANSLITERATION_FAILED", "所有歌词行音译失败",
                    null);
        }
        String plainText = joinTexts(built.lines());
        boolean persisted = true;
        UserError persistenceError = null;
        try {
            var saved = lyricsStore.saveVariant(id, original.lyricsId(), KIND_TRANSLITERATION,
                    sourceLanguage, PROVIDER_TRANSLITERATION, plainText, built.lines());
            if (saved.isEmpty()) {
                persisted = false;
                persistenceError = UserError.fromCode("VARIANT_PERSIST_FAILED",
                        "音译结果已生成，但保存到本地失败，本次仍可查看", "lyrics", null);
            }
        } catch (RuntimeException e) {
            persisted = false;
            persistenceError = UserError.fromCode("VARIANT_PERSIST_FAILED",
                    "音译结果已生成，但保存到本地失败，本次仍可查看", "lyrics", null);
            log.warn("音译结果持久化失败 recordingId={} scheme={} errorType={}", id, scheme,
                    e.getClass().getSimpleName());
        }
        return LyricsVariantView.availableWithPersistence(id, KIND_TRANSLITERATION, sourceLanguage,
                PROVIDER_TRANSLITERATION, scheme.name(), original.lyricsId(), plainText, built.synced(),
                built.lines(), built.partial(), built.failedLineNos(), false, persisted, persistenceError);
    }

    public LyricsVariantsResult variants(String userId, String recordingId, String targetLanguageParam) {
        String id = requireUuid(recordingId);
        requireOwnership(userId, id);
        StoredLyrics original = lyricsStore.find(id).orElse(null);
        if (original == null) {
            return new LyricsVariantsResult(null, null);
        }
        UserSettingRecord setting = loadSetting(userId);
        String provider = resolveTranslationProvider(setting);
        String targetLanguage = resolveTargetLanguage(targetLanguageParam, setting.translationLanguage());
        List<LyricLineDTO> sourceLines = logicalLines(original);
        String sourceLanguage = resolveSourceLanguage(original, sourceLines);
        String effectiveProvider = effectiveTranslationProvider(sourceLanguage, targetLanguage, provider);
        LyricsVariantView translation = cachedVariant(original, KIND_TRANSLATION, targetLanguage,
                effectiveProvider, null, sourceLines).view();
        TransliterationScheme scheme = resolveScheme(sourceLines);
        LyricsVariantView transliteration = null;
        if (scheme != null) {
            transliteration = cachedVariant(original, KIND_TRANSLITERATION, sourceLanguage,
                    PROVIDER_TRANSLITERATION, scheme.name(), sourceLines).view();
        }
        return new LyricsVariantsResult(translation, transliteration);
    }

    private OptionalVariant cachedVariant(StoredLyrics original, String kind, String language,
                                          String provider, String scheme, List<LyricLineDTO> sourceLines) {
        var stored = lyricsStore.findVariant(original.recordingId(), kind, language, provider);
        if (stored.isEmpty()) {
            return new OptionalVariant(null);
        }
        StoredLyrics value = stored.get();
        if (value.sourceLyricsId() != null && !value.sourceLyricsId().equals(original.lyricsId())) {
            return new OptionalVariant(null);
        }
        List<LyricLineDTO> lines = normalizeVariantLines(value.lines());
        Set<Integer> present = new HashSet<>();
        lines.forEach(line -> present.add(line.lineNo()));
        List<Integer> failed = new ArrayList<>();
        for (LyricLineDTO source : sourceLines) {
            if (!present.contains(source.lineNo())) {
                failed.add(source.lineNo());
            }
        }
        boolean synced = lines.stream().anyMatch(line -> line.startMs() != null);
        return new OptionalVariant(LyricsVariantView.available(original.recordingId(), kind, language,
                provider, scheme, original.lyricsId(), value.plainText(), synced, lines,
                !failed.isEmpty(), failed, true));
    }

    private void requireOwnership(String userId, String recordingId) {
        libraryRepository.findDetail(userId, recordingId)
                .orElseThrow(() -> new ResourceNotFoundException("曲目不存在"));
    }

    private UserSettingRecord loadSetting(String userId) {
        return settingsRepository.findUserSetting(userId)
                .orElse(new UserSettingRecord(userId, "zh-CN", true,
                        DEFAULT_TRANSLATION_PROVIDER, DEFAULT_TRANSLATION_LANGUAGE));
    }

    private static List<LyricLineDTO> logicalLines(StoredLyrics original) {
        List<LyricLineDTO> synced = LrcParser.normalize(original.lines());
        if (!synced.isEmpty()) {
            return synced;
        }
        if (original.plainText() == null || original.plainText().isBlank()) {
            return List.of();
        }
        List<LyricLineDTO> lines = new ArrayList<>();
        int lineNo = 1;
        for (String raw : original.plainText().split("\\r?\\n")) {
            String text = raw.trim();
            if (text.isEmpty()) {
                continue;
            }
            lines.add(new LyricLineDTO(lineNo++, null, null, text));
        }
        return lines;
    }

    private static VariantLines buildLines(List<LyricLineDTO> sourceLines, List<String> translated) {
        List<LyricLineDTO> lines = new ArrayList<>();
        List<Integer> failed = new ArrayList<>();
        int index = 0;
        for (LyricLineDTO source : sourceLines) {
            String text = index < translated.size() ? translated.get(index) : null;
            index++;
            if (text == null || text.isBlank()) {
                failed.add(source.lineNo());
                continue;
            }
            lines.add(new LyricLineDTO(source.lineNo(), source.startMs(), source.endMs(), text.trim()));
        }
        return new VariantLines(lines, failed);
    }

    /** 变体行必须保留原 lineNo/时间戳，只做去空与按行号排序，不重新编号 */
    private static List<LyricLineDTO> normalizeVariantLines(List<LyricLineDTO> lines) {
        List<LyricLineDTO> result = new ArrayList<>();
        if (lines == null) {
            return result;
        }
        for (LyricLineDTO line : lines) {
            if (line == null || line.text() == null || line.text().isBlank()) {
                continue;
            }
            result.add(line);
        }
        result.sort((a, b) -> Integer.compare(a.lineNo(), b.lineNo()));
        return result;
    }

    private static String joinTexts(List<LyricLineDTO> lines) {
        StringBuilder builder = new StringBuilder();
        for (LyricLineDTO line : lines) {
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append(line.text());
        }
        return builder.toString();
    }

    private LyricsVariantView mapTranslationFailure(String recordingId, String targetLanguage,
                                                     String provider, ProviderException exception) {
        String providerError = exception.providerErrorCode();
        String detail = exception.getMessage();
        if ("ARGOS_NOT_INSTALLED".equals(providerError)) {
            return LyricsVariantView.unavailable(recordingId, KIND_TRANSLATION, targetLanguage, provider,
                    null, "ARGOS_NOT_INSTALLED", detail == null ? "本地 Argos 翻译组件未安装" : detail, null);
        }
        if ("MODEL_MISSING".equals(providerError)) {
            return LyricsVariantView.unavailable(recordingId, KIND_TRANSLATION, targetLanguage, provider,
                    null, "MODEL_MISSING", detail == null ? "缺少本地翻译语言模型" : detail, null);
        }
        if ("UNSUPPORTED_LANGUAGE_PAIR".equals(providerError)) {
            return LyricsVariantView.unavailable(recordingId, KIND_TRANSLATION, targetLanguage, provider,
                    null, "UNSUPPORTED_LANGUAGE_PAIR", detail == null ? "不支持的语言对" : detail, null);
        }
        if ("API_KEY_MISSING".equals(providerError)) {
            return LyricsVariantView.unavailable(recordingId, KIND_TRANSLATION, targetLanguage, provider,
                    null, "API_KEY_MISSING", "DeepL 未配置 API Key，请在设置中填写", null);
        }
        if ("AUTH_FAILED".equals(providerError)) {
            return LyricsVariantView.unavailable(recordingId, KIND_TRANSLATION, targetLanguage, provider,
                    null, "AUTH_FAILED", "DeepL 鉴权失败，请检查 API Key", null);
        }
        if ("TIMEOUT".equals(providerError)) {
            return LyricsVariantView.unavailable(recordingId, KIND_TRANSLATION, targetLanguage, provider,
                    null, "TRANSLATION_TIMEOUT", "翻译服务响应超时，请检查网络后重试", null);
        }
        if ("NETWORK_ERROR".equals(providerError)) {
            return LyricsVariantView.unavailable(recordingId, KIND_TRANSLATION, targetLanguage, provider,
                    null, "TRANSLATION_NETWORK_ERROR", "无法连接翻译服务，请检查网络后重试", null);
        }
        return switch (exception.errorCode()) {
            case RATE_LIMITED -> LyricsVariantView.unavailable(recordingId,
                    KIND_TRANSLATION, targetLanguage, provider, null, "UPSTREAM_LIMITED",
                    "翻译来源限流，请稍后重试", retryAfterSeconds(exception));
            case QUOTA_EXCEEDED -> LyricsVariantView.unavailable(recordingId,
                    KIND_TRANSLATION, targetLanguage, provider, null, "QUOTA_EXCEEDED",
                    "翻译服务额度已用尽", null);
            default -> LyricsVariantView.unavailable(recordingId, KIND_TRANSLATION, targetLanguage,
                    provider, null, "PROVIDER_UNAVAILABLE", "翻译来源暂不可用", null);
        };
    }

    private LyricsVariantView mapTransliterationFailure(String recordingId, String language,
                                                        TransliterationScheme scheme,
                                                        ProviderException exception) {
        if ("UNSUPPORTED_TRANSLITERATION".equals(exception.providerErrorCode())) {
            return LyricsVariantView.unavailable(recordingId, KIND_TRANSLITERATION, language,
                    PROVIDER_TRANSLITERATION, scheme.name(), "TRANSLITERATION_UNSUPPORTED",
                    "当前歌词语言不支持音译", null);
        }
        if ("TRANSLITERATION_UNAVAILABLE".equals(exception.providerErrorCode())
                || "UNSUPPORTED_TRANSLITERATION".equals(exception.providerErrorCode())) {
            return LyricsVariantView.unavailable(recordingId, KIND_TRANSLITERATION, language,
                    PROVIDER_TRANSLITERATION, scheme.name(), "TRANSLITERATION_UNAVAILABLE",
                    "音译能力当前不可用", null);
        }
        return LyricsVariantView.unavailable(recordingId, KIND_TRANSLITERATION, language,
                PROVIDER_TRANSLITERATION, scheme.name(), "PROVIDER_UNAVAILABLE", "音译服务暂不可用", null);
    }

    private String translationProviderProblem(String provider) {
        if (PROVIDER_LOCAL_SCRIPT.equals(provider)) {
            return null;
        }
        if (!PROVIDER_ARGOS.equals(provider) && !PROVIDER_DEEPL.equals(provider)) {
            return "PROVIDER_DISABLED";
        }
        ProviderProperties.ProviderSetting setting = providerProperties.settingFor(provider);
        if (!setting.isEnabled()) {
            return "PROVIDER_DISABLED";
        }
        if (PROVIDER_DEEPL.equals(provider) && (setting.getApiKey() == null || setting.getApiKey().isBlank())) {
            return "API_KEY_MISSING";
        }
        return null;
    }

    private static String resolveTranslationProvider(UserSettingRecord setting) {
        String provider = setting.translationProvider();
        if (provider == null || provider.isBlank()) {
            return DEFAULT_TRANSLATION_PROVIDER;
        }
        return provider.trim().toLowerCase(Locale.ROOT);
    }

    /** 比较语言；中文按简体/繁体字形区分，其余语言按主代码比较，避免同语言翻译送进 Provider 报“不支持的语言对” */
    private static boolean sameLanguage(String left, String right) {
        String a = baseLanguage(left);
        String b = baseLanguage(right);
        return !a.isEmpty() && a.equals(b);
    }

    private static String baseLanguage(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.startsWith("zh")) {
            if (value.contains("tw") || value.contains("hk") || value.contains("mo") || value.contains("hant")) {
                return "zh-hant";
            }
            return "zh-hans";
        }
        int cut = value.indexOf('-');
        if (cut < 0) {
            cut = value.indexOf('_');
        }
        return cut > 0 ? value.substring(0, cut) : value;
    }

    /** 繁体原文转简体目标属于本地文字形式转换，不调用 DeepL 等在线翻译 Provider */
    private static String effectiveTranslationProvider(String sourceLanguage, String targetLanguage,
                                                       String configuredProvider) {
        return "zh-hant".equals(baseLanguage(sourceLanguage))
                && "zh-hans".equals(baseLanguage(targetLanguage))
                ? PROVIDER_LOCAL_SCRIPT : configuredProvider;
    }

    private static String resolveTargetLanguage(String param, String setting) {
        if (param != null && !param.isBlank()) {
            String language = param.trim();
            if (language.length() > MAX_LANGUAGE_LENGTH) {
                throw new InvalidRequestException("targetLanguage 长度不能超过 16");
            }
            return language;
        }
        if (setting == null || setting.isBlank()) {
            return DEFAULT_TRANSLATION_LANGUAGE;
        }
        return setting.trim();
    }

    /** 依据脚本判断音译方案：含假名走日文罗马音，含汉字走中文拼音，其他语言不支持 */
    private static TransliterationScheme resolveScheme(List<LyricLineDTO> lines) {
        int kana = 0;
        int han = 0;
        int hangul = 0;
        int cyrillic = 0;
        int latin = 0;
        for (LyricLineDTO line : lines) {
            for (int i = 0; i < line.text().length(); i++) {
                char c = line.text().charAt(i);
                Character.UnicodeScript script = Character.UnicodeScript.of(c);
                switch (script) {
                    case HIRAGANA, KATAKANA -> kana++;
                    case HAN -> han++;
                    case HANGUL -> hangul++;
                    case CYRILLIC -> cyrillic++;
                    case LATIN -> latin++;
                    default -> {
                    }
                }
            }
        }
        if (kana > 0) {
            return TransliterationScheme.ROMAJI;
        }
        if (han > 0) {
            return TransliterationScheme.PINYIN;
        }
        // 其他文字（拉丁/西里尔/韩文等）不生成可能错误的音译结果
        return null;
    }

    private static String resolveSourceLanguage(StoredLyrics original, List<LyricLineDTO> lines) {
        int kana = 0;
        int han = 0;
        int hangul = 0;
        int cyrillic = 0;
        int latin = 0;
        for (LyricLineDTO line : lines) {
            for (int i = 0; i < line.text().length(); i++) {
                Character.UnicodeScript script = Character.UnicodeScript.of(line.text().charAt(i));
                switch (script) {
                    case HIRAGANA, KATAKANA -> kana++;
                    case HAN -> han++;
                    case HANGUL -> hangul++;
                    case CYRILLIC -> cyrillic++;
                    case LATIN -> latin++;
                    default -> {
                    }
                }
            }
        }
        if (kana > 0) {
            return "ja-JP";
        }
        if (hangul > 0) {
            return "ko-KR";
        }
        if (han > 0) {
            StringBuilder text = new StringBuilder();
            for (LyricLineDTO line : lines) {
                text.append(line.text()).append('\n');
            }
            String detected = ChineseScriptDetector.detect(text.toString());
            if (detected != null) {
                return detected;
            }
            String stored = original.language();
            if (stored != null && (stored.startsWith("zh") || stored.startsWith("ja"))) {
                return stored;
            }
            return "zh-CN";
        }
        if (cyrillic > 0) {
            return "ru-RU";
        }
        if (latin > 0) {
            return "en";
        }
        String stored = original.language();
        return stored == null || stored.isBlank() ? "und" : stored;
    }

    private static String sourceProvider(String providerId, com.musicbridge.provider.dto.SourceRef source) {
        if (providerId != null && !providerId.isBlank()) {
            return providerId;
        }
        return source == null ? null : source.provider();
    }

    private static boolean isMockProvider(String providerId) {
        return providerId != null && providerId.toLowerCase(Locale.ROOT).startsWith("mock-");
    }

    private static Integer retryAfterSeconds(ProviderException exception) {
        DurationValue value = new DurationValue(exception.retryAfter());
        return value.seconds();
    }

    private static String requireUuid(String raw) {
        if (raw == null || !UUID_PATTERN.matcher(raw).matches()) {
            throw new InvalidRequestException("recordingId 格式非法");
        }
        return raw;
    }

    private record VariantLines(List<LyricLineDTO> lines, List<Integer> failedLineNos) {
        boolean synced() {
            return lines.stream().anyMatch(line -> line.startMs() != null);
        }

        boolean partial() {
            return !failedLineNos.isEmpty();
        }
    }

    private record OptionalVariant(LyricsVariantView view) {
    }

    private record DurationValue(java.time.Duration duration) {
        Integer seconds() {
            if (duration == null || duration.isNegative() || duration.isZero()) {
                return DEFAULT_RETRY_AFTER_SECONDS;
            }
            return (int) Math.max(1, duration.toSeconds());
        }
    }
}
