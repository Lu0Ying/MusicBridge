package com.musicbridge.settings;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.admin.ProviderAdminService;
import com.musicbridge.provider.admin.ProviderStatusDTO;
import com.musicbridge.provider.registry.ProviderRegistry;
import com.musicbridge.web.InvalidRequestException;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * M3 设置服务：歌词偏好按用户持久化；Provider 配置复用现有 ProviderProperties/ProviderRegistry，
 * 只允许覆盖 enabled/priority 两项非密钥配置，API Key 永远不经过接口与渲染层。
 */
@Service
public class SettingsService {

    static final String PROVIDER_OVERRIDES_KEY = "provider_overrides";
    private static final String DEFAULT_LYRICS_LANGUAGE = "zh-CN";
    private static final int MAX_LANGUAGE_LENGTH = 16;
    private static final int MIN_PRIORITY = 1;
    private static final int MAX_PRIORITY = 9999;

    private final SettingsRepository repository;
    private final ProviderAdminService adminService;
    private final ProviderRegistry registry;
    private final ProviderProperties providerProperties;
    private final ObjectMapper objectMapper;
    private final Environment environment;

    public SettingsService(SettingsRepository repository,
                           ProviderAdminService adminService,
                           ProviderRegistry registry,
                           ProviderProperties providerProperties,
                           ObjectMapper objectMapper,
                           Environment environment) {
        this.repository = repository;
        this.adminService = adminService;
        this.registry = registry;
        this.providerProperties = providerProperties;
        this.objectMapper = objectMapper;
        this.environment = environment;
    }

    public SettingsView get(String userId) {
        UserSettingRecord setting = repository.findUserSetting(userId)
                .orElse(new UserSettingRecord(userId, DEFAULT_LYRICS_LANGUAGE, true));
        return new SettingsView(new LyricsPreference(setting.lyricsLanguage(), setting.lyricsPreferSynced()),
                providerViews());
    }

    @Transactional
    public SettingsView update(String userId, SettingsUpdateRequest request) {
        if (request == null) {
            throw new InvalidRequestException("请求体不能为空");
        }
        if (request.lyrics() != null) {
            String language = validateLanguage(request.lyrics().language());
            Boolean preferSynced = request.lyrics().preferSynced();
            if (preferSynced == null) {
                throw new InvalidRequestException("lyrics.preferSynced 不能为空");
            }
            repository.upsertUserSetting(userId, language, preferSynced);
        }
        if (request.providers() != null) {
            Map<String, ProviderOverride> overrides = validateProviderUpdates(request.providers());
            repository.upsertAppSetting(PROVIDER_OVERRIDES_KEY, writeJson(overrides));
            applyOverrides(overrides);
        }
        return get(userId);
    }

    /** 启动时恢复已保存的 Provider 非密钥覆盖配置 */
    public void applyStoredProviderOverrides() {
        repository.findAppSetting(PROVIDER_OVERRIDES_KEY).ifPresent(json -> {
            try {
                Map<String, ProviderOverride> overrides = objectMapper.readValue(json,
                        new TypeReference<Map<String, ProviderOverride>>() {
                        });
                applyOverrides(overrides);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("Provider 设置解析失败", e);
            }
        });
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

    private static String validateLanguage(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new InvalidRequestException("lyrics.language 不能为空");
        }
        String language = raw.trim();
        if (language.length() > MAX_LANGUAGE_LENGTH) {
            throw new InvalidRequestException("lyrics.language 长度不能超过 16");
        }
        return language;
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
            throw new IllegalStateException("Provider 设置序列化失败", e);
        }
    }

    public record LyricsPreference(String language, boolean preferSynced) {
    }

    public record ProviderConfigView(String providerId, String capability, boolean enabled, int priority,
                                     boolean configReady, List<String> missingConfigItems,
                                     boolean runtimeDisabled, String runtimeDisableReason) {
    }

    public record SettingsView(LyricsPreference lyrics, List<ProviderConfigView> providers) {
    }

    public record LyricsUpdate(String language, Boolean preferSynced) {
    }

    public record ProviderUpdate(String providerId, Boolean enabled, Integer priority) {
    }

    public record SettingsUpdateRequest(LyricsUpdate lyrics, List<ProviderUpdate> providers) {
    }

    public record ProviderOverride(Boolean enabled, Integer priority) {
    }
}
