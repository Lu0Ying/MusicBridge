package com.musicbridge.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.MusicProvider;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.admin.ProviderAdminService;
import com.musicbridge.provider.admin.ProviderStatusDTO;
import com.musicbridge.provider.health.ProviderConfigStatus;
import com.musicbridge.provider.health.ProviderHealth;
import com.musicbridge.provider.manager.ProviderRuntimeState;
import com.musicbridge.provider.registry.ProviderRegistry;
import com.musicbridge.web.InvalidRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * M7 设置：AI 歌词草稿默认关闭、Provider 配置状态与密钥只写不读。
 */
class SettingsServiceAiTest {

    private SettingsRepository repository;
    private ProviderAdminService adminService;
    private ProviderRegistry registry;
    private ProviderProperties providerProperties;
    private MockEnvironment environment;
    private SettingsService service;

    @BeforeEach
    void setUp() {
        repository = mock(SettingsRepository.class);
        adminService = mock(ProviderAdminService.class);
        registry = mock(ProviderRegistry.class);
        providerProperties = new ProviderProperties();
        environment = new MockEnvironment();
        environment.setActiveProfiles("local");
        when(adminService.listProviders()).thenReturn(List.of(new ProviderStatusDTO(
                "openai-compatible", ProviderCapability.LYRICS_GENERATION, false, 100,
                false, List.of("base-url", "model", "api-key"), null, false, null, null, null)));
        MusicProvider aiProvider = new MusicProvider() {
            @Override
            public String id() {
                return "openai-compatible";
            }

            @Override
            public ProviderCapability capability() {
                return ProviderCapability.LYRICS_GENERATION;
            }

            @Override
            public ProviderConfigStatus checkConfig() {
                ProviderProperties.ProviderSetting setting = providerProperties.settingFor("openai-compatible");
                java.util.List<String> missing = new java.util.ArrayList<>();
                if (setting.getBaseUrl() == null || setting.getBaseUrl().isBlank()) {
                    missing.add("base-url");
                }
                if (setting.getModel() == null || setting.getModel().isBlank()) {
                    missing.add("model");
                }
                if (setting.getApiKey() == null || setting.getApiKey().isBlank()) {
                    missing.add("api-key");
                }
                return missing.isEmpty() ? ProviderConfigStatus.ok() : ProviderConfigStatus.missing(
                        missing.toArray(new String[0]));
            }

            @Override
            public ProviderHealth probeHealth() {
                return ProviderHealth.unknown("test");
            }
        };
        when(registry.find("openai-compatible")).thenReturn(Optional.of(aiProvider));
        when(repository.findUserSetting("user-1")).thenReturn(Optional.empty());
        service = new SettingsService(repository, adminService, registry, providerProperties,
                new ObjectMapper(), environment, new ProviderRuntimeState());
    }

    @Test
    void aiLyricsDisabledByDefaultAndKeyNotExposed() {
        SettingsService.SettingsView view = service.get("user-1");
        assertFalse(view.aiLyrics().enabled());
        assertEquals("openai-compatible", view.aiLyrics().provider());
        assertFalse(view.aiLyrics().apiKeyConfigured());
        assertFalse(view.aiLyrics().providerReady());
        assertTrue(view.aiLyrics().missingConfigItems().contains("base-url"));
    }

    @Test
    void updatePersistsSwitchAndProviderConfigWithWriteOnlyKey() {
        when(repository.findUserSetting("user-1")).thenReturn(Optional.of(
                new UserSettingRecord("user-1", "zh-CN", true, "argos", "zh-CN", true)));

        SettingsService.SettingsView view = service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null, null, null,
                        new SettingsService.AiLyricsUpdate(true, "https://llm.test/v1", "model-x",
                                "secret-ai-key")));

        verify(repository).upsertUserSetting("user-1", "zh-CN", true, "argos", "zh-CN", true);
        verify(repository).upsertAppSetting(eq(SettingsService.AI_LYRICS_CONFIG_APP_SETTING),
                org.mockito.ArgumentMatchers.contains("https://llm.test/v1"));
        verify(repository).upsertAppSetting(eq(SettingsService.AI_LYRICS_API_KEY_APP_SETTING), anyString());
        ProviderProperties.ProviderSetting setting = providerProperties.settingFor("openai-compatible");
        assertEquals("https://llm.test/v1", setting.getBaseUrl());
        assertEquals("model-x", setting.getModel());
        assertEquals("secret-ai-key", setting.getApiKey());
        assertTrue(setting.isEnabled());
        assertTrue(view.aiLyrics().enabled());
        assertTrue(view.aiLyrics().apiKeyConfigured());
        assertTrue(view.aiLyrics().providerReady());
        assertFalse(view.toString().contains("secret-ai-key"));
    }

    @Test
    void storedAiConfigAndKeyRestoredOnBootstrapWithoutReturningKey() {
        when(repository.findAppSetting(SettingsService.AI_LYRICS_CONFIG_APP_SETTING))
                .thenReturn(Optional.of("{\"baseUrl\":\"https://llm.test/v1\",\"model\":\"model-y\"}"));
        when(repository.findAppSetting(SettingsService.AI_LYRICS_API_KEY_APP_SETTING))
                .thenReturn(Optional.of("\"stored-ai-secret\""));
        when(repository.findUserSetting("user-1")).thenReturn(Optional.of(
                new UserSettingRecord("user-1", "zh-CN", true, "argos", "zh-CN", true)));

        service.applyStoredProviderOverrides();

        ProviderProperties.ProviderSetting setting = providerProperties.settingFor("openai-compatible");
        assertEquals("https://llm.test/v1", setting.getBaseUrl());
        assertEquals("model-y", setting.getModel());
        assertEquals("stored-ai-secret", setting.getApiKey());
        assertTrue(setting.isEnabled());
        assertTrue(service.get("user-1").aiLyrics().apiKeyConfigured());
        assertFalse(service.get("user-1").toString().contains("stored-ai-secret"));
    }

    @Test
    void aiConfigStillEnablesProviderWhenStaleProviderSnapshotDisablesIt() {
        when(repository.findUserSetting("user-1")).thenReturn(Optional.empty());

        SettingsService.SettingsView view = service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null,
                        List.of(new SettingsService.ProviderUpdate("openai-compatible", false, 100)),
                        null,
                        new SettingsService.AiLyricsUpdate(true, "https://llm.test/v1", "model-x",
                                "secret-ai-key")));

        ProviderProperties.ProviderSetting setting = providerProperties.settingFor("openai-compatible");
        assertTrue(setting.isEnabled());
        assertTrue(view.aiLyrics().providerEnabled());
        verify(repository).upsertAppSetting(
                org.mockito.ArgumentMatchers.eq(SettingsService.PROVIDER_OVERRIDES_KEY),
                org.mockito.ArgumentMatchers.contains("\"enabled\":true"));
    }

    @Test
    void explicitlyDisabledAiProviderStaysDisabledWhenConfigUnchangedAndKeyNotResent() {
        when(repository.findUserSetting("user-1")).thenReturn(Optional.of(
                new UserSettingRecord("user-1", "zh-CN", true, "argos", "zh-CN", true)));
        ProviderProperties.ProviderSetting setting = providerProperties.getEntries()
                .computeIfAbsent("openai-compatible", key -> new ProviderProperties.ProviderSetting());
        setting.setBaseUrl("https://llm.test/v1");
        setting.setModel("model-x");
        setting.setEnabled(true);

        SettingsService.SettingsView view = service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null,
                        List.of(new SettingsService.ProviderUpdate("openai-compatible", false, 100)),
                        null,
                        new SettingsService.AiLyricsUpdate(true, "https://llm.test/v1", "model-x", null)));

        assertFalse(setting.isEnabled());
        assertFalse(view.aiLyrics().providerEnabled());
    }

    @Test
    void rejectsInvalidAiSettings() {
        assertThrows(InvalidRequestException.class, () -> service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null, null, null,
                        new SettingsService.AiLyricsUpdate(true, "ftp://bad", "m", null))));
        assertThrows(InvalidRequestException.class, () -> service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null, null, null,
                        new SettingsService.AiLyricsUpdate(true, "https://llm.test/v1", " ", null))));
        assertThrows(InvalidRequestException.class, () -> service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null, null, null,
                        new SettingsService.AiLyricsUpdate(true, "https://user:pass@llm.test/v1", "m", null))));
        assertThrows(InvalidRequestException.class, () -> service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null, null, null,
                        new SettingsService.AiLyricsUpdate(true, "https://llm.test/v1", "m", "bad\nkey"))));
        verify(repository, never()).upsertUserSetting(anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyBoolean(), anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyBoolean());
    }
}
