package com.musicbridge.settings;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.MusicProvider;
import com.musicbridge.provider.admin.ProviderAdminService;
import com.musicbridge.provider.admin.ProviderStatusDTO;
import com.musicbridge.provider.health.ProviderConfigStatus;
import com.musicbridge.provider.manager.ProviderRuntimeState;
import com.musicbridge.provider.registry.ProviderRegistry;
import com.musicbridge.web.InvalidRequestException;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 设置服务：歌词偏好、翻译 Provider/目标语言与 M7 AI 歌词草稿开关；
 * Provider 配置复用现有 ProviderProperties/ProviderRegistry，只覆盖 enabled/priority；
 * DeepL Key 与 AI 模型 API Key 仅后端保存与使用，永远不通过接口返回或写入日志。
 */
@Service
public class SettingsService {

    static final String PROVIDER_OVERRIDES_KEY = "provider_overrides";
    static final String DEEPL_API_KEY_APP_SETTING = "deepl_api_key";
    static final String AI_LYRICS_CONFIG_APP_SETTING = "ai_lyrics_config";
    static final String AI_LYRICS_API_KEY_APP_SETTING = "ai_lyrics_api_key";
    static final String AUDD_API_KEY_APP_SETTING = "audd_api_key";
    static final String AI_PROVIDER_ID = "openai-compatible";
    static final String AUDD_PROVIDER_ID = "audd";
    private static final String DEFAULT_LYRICS_LANGUAGE = "zh-CN";
    private static final String DEFAULT_TRANSLATION_PROVIDER = "argos";
    private static final String DEFAULT_TRANSLATION_LANGUAGE = "zh-CN";
    private static final Set<String> ALLOWED_TRANSLATION_PROVIDERS = Set.of("argos", "deepl");
    private static final int MAX_LANGUAGE_LENGTH = 16;
    private static final int MAX_API_KEY_LENGTH = 512;
    private static final int MAX_BASE_URL_LENGTH = 512;
    private static final int MAX_MODEL_LENGTH = 128;
    private static final int MIN_PRIORITY = 1;
    private static final int MAX_PRIORITY = 9999;

    private final SettingsRepository repository;
    private final ProviderAdminService adminService;
    private final ProviderRegistry registry;
    private final ProviderProperties providerProperties;
    private final ObjectMapper objectMapper;
    private final Environment environment;
    private final ProviderRuntimeState runtimeState;

    public SettingsService(SettingsRepository repository,
                           ProviderAdminService adminService,
                           ProviderRegistry registry,
                           ProviderProperties providerProperties,
                           ObjectMapper objectMapper,
                           Environment environment,
                           ProviderRuntimeState runtimeState) {
        this.repository = repository;
        this.adminService = adminService;
        this.registry = registry;
        this.providerProperties = providerProperties;
        this.objectMapper = objectMapper;
        this.environment = environment;
        this.runtimeState = runtimeState;
    }

    public SettingsView get(String userId) {
        UserSettingRecord setting = loadSetting(userId);
        boolean deeplConfigured = isDeeplKeyConfigured();
        TranslationSettings translation = new TranslationSettings(setting.translationProvider(),
                setting.translationLanguage(), deeplConfigured);
        return new SettingsView(new LyricsPreference(setting.lyricsLanguage(), setting.lyricsPreferSynced()),
                translation, buildAiLyricsSettings(setting.aiLyricsEnabled()),
                buildRecognitionSettings(), providerViews());
    }

    @Transactional
    public SettingsView update(String userId, SettingsUpdateRequest request) {
        if (request == null) {
            throw new InvalidRequestException("请求体不能为空");
        }
        // 先完成纯输入校验：非法字段不应在 Provider 开关已应用后才报错，避免运行时配置与持久化结果不一致
        validateUpdateInputs(request);
        UserSettingRecord current = loadSetting(userId);
        String lyricsLanguage = current.lyricsLanguage();
        boolean preferSynced = current.lyricsPreferSynced();
        String translationProvider = current.translationProvider();
        String translationLanguage = current.translationLanguage();
        boolean aiLyricsEnabled = current.aiLyricsEnabled();
        boolean userSettingChanged = false;
        boolean aiSettingChanged = false;

        // 先校验并应用 Provider 开关/优先级，再由本次显式提交的密钥或 AI 配置按需自动启用；
        // 否则桌面端一次保存携带的旧 providers 快照会把刚配置好的 AudD / AI Provider 重新关掉。
        Map<String, ProviderOverride> providerOverrides = request.providers() == null
                ? null : validateProviderUpdates(request.providers());
        if (providerOverrides != null) {
            applyOverrides(providerOverrides);
        }

        if (request.lyrics() != null) {
            lyricsLanguage = validateLanguage(request.lyrics().language(), "lyrics.language");
            if (request.lyrics().preferSynced() == null) {
                throw new InvalidRequestException("lyrics.preferSynced 不能为空");
            }
            preferSynced = request.lyrics().preferSynced();
            userSettingChanged = true;
        }
        if (request.translation() != null) {
            TranslationUpdate translation = request.translation();
            if (translation.provider() != null) {
                translationProvider = validateTranslationProvider(translation.provider());
            }
            if (translation.targetLanguage() != null) {
                translationLanguage = validateLanguage(translation.targetLanguage(),
                        "translation.targetLanguage");
            }
            if (translation.deeplApiKey() != null) {
                applyDeeplApiKey(translation.deeplApiKey());
            }
            userSettingChanged = true;
        }
        if (request.aiLyrics() != null) {
            AiLyricsUpdate ai = request.aiLyrics();
            if (ai.enabled() != null) {
                aiLyricsEnabled = ai.enabled();
            }
            boolean configTouched = false;
            boolean apiKeySupplied = false;
            boolean enableRequested = Boolean.TRUE.equals(ai.enabled()) && !current.aiLyricsEnabled();
            ProviderProperties.ProviderSetting providerSetting = aiProviderSetting();
            boolean configChanged = false;
            if (ai.baseUrl() != null) {
                String baseUrl = validateAiBaseUrl(ai.baseUrl());
                if (!baseUrl.equals(providerSetting.getBaseUrl())) {
                    providerSetting.setBaseUrl(baseUrl);
                    configChanged = true;
                }
                configTouched = true;
            }
            if (ai.model() != null) {
                String model = validateAiModel(ai.model());
                if (!model.equals(providerSetting.getModel())) {
                    providerSetting.setModel(model);
                    configChanged = true;
                }
                configTouched = true;
            }
            if (ai.apiKey() != null) {
                String aiKey = ai.apiKey().trim();
                if (!aiKey.isEmpty()) {
                    applyAiApiKey(ai.apiKey());
                    apiKeySupplied = true;
                }
                configTouched = true;
            }
            if (configTouched) {
                String baseUrl = providerSetting.getBaseUrl() == null ? "" : providerSetting.getBaseUrl().trim();
                String model = providerSetting.getModel() == null ? "" : providerSetting.getModel().trim();
                repository.upsertAppSetting(AI_LYRICS_CONFIG_APP_SETTING,
                        writeJson(new AiConfig(baseUrl, model)));
                // 仅在配置确有变化、新提供密钥或用户刚打开 AI 开关时自动启用 Provider；
                // 已配置完成后在高级 Provider 列表里主动关闭 Openai-compatible 时不再被重新打开。
                if (!baseUrl.isBlank() && !model.isBlank()
                        && (configChanged || apiKeySupplied || enableRequested)) {
                    providerSetting.setEnabled(true);
                    runtimeState.enableProvider(AI_PROVIDER_ID);
                    markProviderEnabled(providerOverrides, AI_PROVIDER_ID);
                }
            }
            aiSettingChanged = true;
        }
        if (userSettingChanged || aiSettingChanged) {
            if (aiSettingChanged) {
                repository.upsertUserSetting(userId, lyricsLanguage, preferSynced,
                        translationProvider, translationLanguage, aiLyricsEnabled);
            } else {
                repository.upsertUserSetting(userId, lyricsLanguage, preferSynced,
                        translationProvider, translationLanguage);
            }
        }
        if (request.recognition() != null && request.recognition().apiKey() != null) {
            String auddKey = request.recognition().apiKey().trim();
            applyAuddApiKey(request.recognition().apiKey());
            if (!auddKey.isEmpty()) {
                markProviderEnabled(providerOverrides, AUDD_PROVIDER_ID);
            }
        }
        if (providerOverrides != null) {
            repository.upsertAppSetting(PROVIDER_OVERRIDES_KEY, writeJson(providerOverrides));
        }
        return get(userId);
    }

    /** 启动时恢复已保存的 Provider 非密钥覆盖配置、DeepL Key 与 AI 歌词 Provider 配置（仅作用于后端内存配置） */
    public void applyStoredProviderOverrides() {
        Map<String, ProviderOverride> overrides = null;
        Optional<String> overrideJson = repository.findAppSetting(PROVIDER_OVERRIDES_KEY);
        if (overrideJson.isPresent()) {
            try {
                overrides = objectMapper.readValue(overrideJson.get(),
                        new TypeReference<Map<String, ProviderOverride>>() {
                        });
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("Provider 设置解析失败", e);
            }
        }
        repository.findAppSetting(AI_LYRICS_CONFIG_APP_SETTING).ifPresent(json -> {
            try {
                AiConfig config = objectMapper.readValue(json, AiConfig.class);
                ProviderProperties.ProviderSetting setting = aiProviderSetting();
                if (config.baseUrl() != null) {
                    setting.setBaseUrl(config.baseUrl());
                }
                if (config.model() != null) {
                    setting.setModel(config.model());
                }
                if (config.baseUrl() != null && !config.baseUrl().isBlank()
                        && config.model() != null && !config.model().isBlank()) {
                    setting.setEnabled(true);
                    runtimeState.enableProvider(AI_PROVIDER_ID);
                }
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("AI 歌词 Provider 配置解析失败", e);
            }
        });
        repository.findAppSetting(AI_LYRICS_API_KEY_APP_SETTING).ifPresent(json -> {
            try {
                String key = objectMapper.readValue(json, String.class);
                if (key != null && !key.isBlank()) {
                    aiProviderSetting().setApiKey(key);
                    runtimeState.enableProvider(AI_PROVIDER_ID);
                }
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("AI 歌词 Provider 密钥配置解析失败", e);
            }
        });
        repository.findAppSetting(DEEPL_API_KEY_APP_SETTING).ifPresent(json -> {
            try {
                String key = objectMapper.readValue(json, String.class);
                if (key != null && !key.isBlank()) {
                    applyDeepLKeyToProperties(key);
                }
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("DeepL 密钥配置解析失败", e);
            }
        });
        repository.findAppSetting(AUDD_API_KEY_APP_SETTING).ifPresent(json -> {
            try {
                String key = objectMapper.readValue(json, String.class);
                if (key != null && !key.isBlank()) {
                    applyAuddKeyToProperties(key);
                }
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("AudD 密钥配置解析失败", e);
            }
        });
        if (overrides != null) {
            applyOverrides(overrides);
        }
    }

    private AiLyricsSettings buildAiLyricsSettings(boolean enabled) {
        ProviderProperties.ProviderSetting setting = providerProperties.settingFor(AI_PROVIDER_ID);
        ProviderConfigStatus status = registry.find(AI_PROVIDER_ID)
                .map(MusicProvider::checkConfig)
                .orElse(ProviderConfigStatus.missing("provider"));
        String baseUrl = setting.getBaseUrl() == null || setting.getBaseUrl().isBlank()
                ? null : setting.getBaseUrl().trim();
        String model = setting.getModel() == null || setting.getModel().isBlank()
                ? null : setting.getModel().trim();
        boolean apiKeyConfigured = setting.getApiKey() != null && !setting.getApiKey().isBlank();
        return new AiLyricsSettings(enabled, AI_PROVIDER_ID, model, baseUrl, apiKeyConfigured,
                status.ready(), setting.isEnabled(), status.missingItems());
    }

    private ProviderProperties.ProviderSetting aiProviderSetting() {
        return providerProperties.getEntries().computeIfAbsent(AI_PROVIDER_ID,
                key -> new ProviderProperties.ProviderSetting());
    }

    private void applyDeeplApiKey(String rawKey) {
        String key = rawKey.trim();
        if (key.isEmpty()) {
            return;
        }
        if (key.length() > 256 || key.contains("\n") || key.contains("\r")) {
            throw new InvalidRequestException("deeplApiKey 格式非法");
        }
        repository.upsertAppSetting(DEEPL_API_KEY_APP_SETTING, writeJson(key));
        applyDeepLKeyToProperties(key);
    }

    private void applyDeepLKeyToProperties(String key) {
        ProviderProperties.ProviderSetting setting = providerProperties.getEntries()
                .computeIfAbsent("deepl", id -> new ProviderProperties.ProviderSetting());
        setting.setApiKey(key);
        runtimeState.enableProvider("deepl");
    }

    private void applyAiApiKey(String rawKey) {
        String key = rawKey.trim();
        if (key.isEmpty()) {
            return;
        }
        if (key.length() > MAX_API_KEY_LENGTH || key.contains("\n") || key.contains("\r")) {
            throw new InvalidRequestException("aiLyrics.apiKey 格式非法");
        }
        repository.upsertAppSetting(AI_LYRICS_API_KEY_APP_SETTING, writeJson(key));
        aiProviderSetting().setApiKey(key);
        runtimeState.enableProvider(AI_PROVIDER_ID);
    }

    private RecognitionSettings buildRecognitionSettings() {
        ProviderConfigStatus status = registry.find(AUDD_PROVIDER_ID)
                .map(MusicProvider::checkConfig)
                .orElse(ProviderConfigStatus.missing("provider"));
        ProviderProperties.ProviderSetting setting = providerProperties.settingFor(AUDD_PROVIDER_ID);
        boolean apiKeyConfigured = setting.getApiKey() != null && !setting.getApiKey().isBlank();
        return new RecognitionSettings(apiKeyConfigured, status.ready(), setting.isEnabled(),
                status.missingItems());
    }

    private void applyAuddApiKey(String rawKey) {
        String key = rawKey.trim();
        if (key.isEmpty()) {
            return;
        }
        if (key.length() > MAX_API_KEY_LENGTH || key.contains("\n") || key.contains("\r")) {
            throw new InvalidRequestException("recognition.apiKey 格式非法");
        }
        repository.upsertAppSetting(AUDD_API_KEY_APP_SETTING, writeJson(key));
        applyAuddKeyToProperties(key);
    }

    private void applyAuddKeyToProperties(String key) {
        ProviderProperties.ProviderSetting setting = providerProperties.getEntries()
                .computeIfAbsent(AUDD_PROVIDER_ID, id -> new ProviderProperties.ProviderSetting());
        setting.setApiKey(key);
        setting.setEnabled(true);
        runtimeState.enableProvider(AUDD_PROVIDER_ID);
    }

    /** 显式配置自动启用 Provider 后，同步覆盖本次请求里同 Provider 的旧“未启用”快照，保证重启后仍启用 */
    private static void markProviderEnabled(Map<String, ProviderOverride> overrides, String providerId) {
        if (overrides == null) {
            return;
        }
        ProviderOverride existing = overrides.get(providerId);
        if (existing != null && Boolean.FALSE.equals(existing.enabled())) {
            overrides.put(providerId, new ProviderOverride(true, existing.priority()));
        }
    }

    private boolean isDeeplKeyConfigured() {
        String key = providerProperties.settingFor("deepl").getApiKey();
        return key != null && !key.isBlank();
    }

    private UserSettingRecord loadSetting(String userId) {
        return repository.findUserSetting(userId)
                .orElse(new UserSettingRecord(userId, DEFAULT_LYRICS_LANGUAGE, true,
                        DEFAULT_TRANSLATION_PROVIDER, DEFAULT_TRANSLATION_LANGUAGE, false));
    }

    private void applyOverrides(Map<String, ProviderOverride> overrides) {
        overrides.forEach((providerId, override) -> {
            if (providerId == null || override == null) {
                return;
            }
            if (isMockProvider(providerId) && override.enabled() != null && override.enabled()
                    && !mockAllowed()) {
                return;
            }
            ProviderProperties.ProviderSetting setting = providerProperties.getEntries()
                    .computeIfAbsent(providerId, key -> new ProviderProperties.ProviderSetting());
            if (override.enabled() != null) {
                setting.setEnabled(override.enabled());
                if (override.enabled()) {
                    runtimeState.enableProvider(providerId);
                }
            }
            if (override.priority() != null) {
                setting.setPriority(override.priority());
            }
        });
    }

    private Map<String, ProviderOverride> validateProviderUpdates(List<ProviderUpdate> updates) {
        Map<String, ProviderOverride> result = new LinkedHashMap<>();
        for (ProviderUpdate update : updates) {
            if (update == null || update.providerId() == null || update.providerId().isBlank()) {
                throw new InvalidRequestException("providerId 不能为空");
            }
            String providerId = update.providerId().trim();
            if (registry.find(providerId).isEmpty()) {
                throw new InvalidRequestException("Provider 不存在: " + providerId);
            }
            if (update.enabled() == null) {
                throw new InvalidRequestException("provider.enabled 不能为空");
            }
            if (update.priority() == null || update.priority() < MIN_PRIORITY
                    || update.priority() > MAX_PRIORITY) {
                throw new InvalidRequestException("provider.priority 必须在 1–9999 之间");
            }
            if (isMockProvider(providerId) && update.enabled() && !mockAllowed()) {
                throw new InvalidRequestException("仅 local/test 环境允许启用 Mock Provider");
            }
            result.put(providerId, new ProviderOverride(update.enabled(), update.priority()));
        }
        return result;
    }

    private List<ProviderConfigView> providerViews() {
        List<ProviderConfigView> views = new ArrayList<>();
        for (ProviderStatusDTO status : adminService.listProviders()) {
            views.add(new ProviderConfigView(status.providerId(), status.capability().name(),
                    status.enabled(), status.priority(), status.configReady(),
                    status.missingConfigItems(), status.runtimeDisabled(), status.runtimeDisableReason()));
        }
        return views;
    }

    /** 纯校验：不读写配置、不修改运行时 Provider 状态，可由 update() 在应用任何变更之前调用 */
    private static void validateUpdateInputs(SettingsUpdateRequest request) {
        if (request.lyrics() != null) {
            validateLanguage(request.lyrics().language(), "lyrics.language");
            if (request.lyrics().preferSynced() == null) {
                throw new InvalidRequestException("lyrics.preferSynced 不能为空");
            }
        }
        if (request.translation() != null) {
            TranslationUpdate translation = request.translation();
            if (translation.provider() != null) {
                validateTranslationProvider(translation.provider());
            }
            if (translation.targetLanguage() != null) {
                validateLanguage(translation.targetLanguage(), "translation.targetLanguage");
            }
        }
        if (request.aiLyrics() != null) {
            AiLyricsUpdate ai = request.aiLyrics();
            if (ai.baseUrl() != null) {
                validateAiBaseUrl(ai.baseUrl());
            }
            if (ai.model() != null) {
                validateAiModel(ai.model());
            }
        }
    }

    private static String validateLanguage(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw new InvalidRequestException(field + " 不能为空");
        }
        String language = raw.trim();
        if (language.length() > MAX_LANGUAGE_LENGTH) {
            throw new InvalidRequestException(field + " 长度不能超过 16");
        }
        return language;
    }

    private static String validateTranslationProvider(String raw) {
        String provider = raw.trim().toLowerCase(Locale.ROOT);
        if (!ALLOWED_TRANSLATION_PROVIDERS.contains(provider)) {
            throw new InvalidRequestException("translation.provider 仅支持 argos/deepl");
        }
        return provider;
    }

    private static String validateAiBaseUrl(String raw) {
        String value = raw.trim();
        if (value.isEmpty()) {
            return "";
        }
        if (value.length() > MAX_BASE_URL_LENGTH || containsControl(value)) {
            throw new InvalidRequestException("aiLyrics.baseUrl 格式非法");
        }
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new InvalidRequestException("aiLyrics.baseUrl 不是合法 URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ((!scheme.equals("http") && !scheme.equals("https")) || uri.getHost() == null
                || uri.getUserInfo() != null) {
            throw new InvalidRequestException("aiLyrics.baseUrl 仅支持 http/https 且不能包含凭据");
        }
        return value;
    }

    private static String validateAiModel(String raw) {
        String value = raw.trim();
        if (value.isEmpty() || value.length() > MAX_MODEL_LENGTH || containsControl(value)) {
            throw new InvalidRequestException("aiLyrics.model 格式非法或为空");
        }
        return value;
    }

    private static boolean containsControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                return true;
            }
        }
        return false;
    }

    private boolean mockAllowed() {
        List<String> profiles = List.of(environment.getActiveProfiles());
        return !profiles.isEmpty()
                && profiles.stream().allMatch(profile -> "local".equals(profile) || "test".equals(profile));
    }

    private static boolean isMockProvider(String providerId) {
        return providerId.toLowerCase(Locale.ROOT).startsWith("mock-");
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("设置序列化失败", e);
        }
    }

    private static AiLyricsSettings defaultAiSettings() {
        return new AiLyricsSettings(false, AI_PROVIDER_ID, null, null, false, false, false,
                List.of("provider"));
    }

    private static RecognitionSettings defaultRecognitionSettings() {
        return new RecognitionSettings(false, false, false, List.of("provider"));
    }

    public record LyricsPreference(String language, boolean preferSynced) {
    }

    public record TranslationSettings(String provider, String targetLanguage, boolean deeplKeyConfigured) {
    }

    public record RecognitionSettings(boolean apiKeyConfigured, boolean providerReady,
                                      boolean providerEnabled, List<String> missingConfigItems) {
        public RecognitionSettings {
            missingConfigItems = missingConfigItems == null ? List.of() : List.copyOf(missingConfigItems);
        }
    }

    public record AiLyricsSettings(boolean enabled,
                                   String provider,
                                   String model,
                                   String baseUrl,
                                   boolean apiKeyConfigured,
                                   boolean providerReady,
                                   boolean providerEnabled,
                                   List<String> missingConfigItems) {
        public AiLyricsSettings {
            missingConfigItems = missingConfigItems == null ? List.of() : List.copyOf(missingConfigItems);
        }
    }

    public record ProviderConfigView(String providerId, String capability, boolean enabled, int priority,
                                     boolean configReady, List<String> missingConfigItems,
                                     boolean runtimeDisabled, String runtimeDisableReason) {
    }

    public record SettingsView(LyricsPreference lyrics, TranslationSettings translation,
                               AiLyricsSettings aiLyrics, RecognitionSettings recognition,
                               List<ProviderConfigView> providers) {

        public SettingsView(LyricsPreference lyrics, TranslationSettings translation,
                            AiLyricsSettings aiLyrics, List<ProviderConfigView> providers) {
            this(lyrics, translation, aiLyrics, defaultRecognitionSettings(), providers);
        }

        public SettingsView(LyricsPreference lyrics, TranslationSettings translation,
                            List<ProviderConfigView> providers) {
            this(lyrics, translation, defaultAiSettings(), defaultRecognitionSettings(), providers);
        }

        public SettingsView(LyricsPreference lyrics, List<ProviderConfigView> providers) {
            this(lyrics, new TranslationSettings(DEFAULT_TRANSLATION_PROVIDER,
                    DEFAULT_TRANSLATION_LANGUAGE, false), defaultAiSettings(),
                    defaultRecognitionSettings(), providers);
        }
    }

    public record LyricsUpdate(String language, Boolean preferSynced) {
    }

    public record TranslationUpdate(String provider, String targetLanguage, String deeplApiKey) {
    }

    public record AiLyricsUpdate(Boolean enabled, String baseUrl, String model, String apiKey) {
    }

    public record RecognitionUpdate(String apiKey) {
    }

    public record ProviderUpdate(String providerId, Boolean enabled, Integer priority) {
    }

    public record SettingsUpdateRequest(LyricsUpdate lyrics, List<ProviderUpdate> providers,
                                        TranslationUpdate translation, AiLyricsUpdate aiLyrics,
                                        RecognitionUpdate recognition) {

        public SettingsUpdateRequest(LyricsUpdate lyrics, List<ProviderUpdate> providers) {
            this(lyrics, providers, null, null, null);
        }

        public SettingsUpdateRequest(LyricsUpdate lyrics, List<ProviderUpdate> providers,
                                     TranslationUpdate translation) {
            this(lyrics, providers, translation, null, null);
        }

        public SettingsUpdateRequest(LyricsUpdate lyrics, List<ProviderUpdate> providers,
                                     TranslationUpdate translation, AiLyricsUpdate aiLyrics) {
            this(lyrics, providers, translation, aiLyrics, null);
        }
    }

    public record ProviderOverride(Boolean enabled, Integer priority) {
    }

    private record AiConfig(String baseUrl, String model) {
    }
}
