package com.musicbridge.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.MusicProvider;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.admin.ProviderAdminService;
import com.musicbridge.provider.admin.ProviderStatusDTO;
import com.musicbridge.provider.circuit.CircuitState;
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
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 设置服务：歌词偏好持久化、Provider 非密钥配置覆盖、Mock 守卫与校验。
 */
class SettingsServiceTest {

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
        when(registry.find("audd")).thenReturn(Optional.of(mock(MusicProvider.class)));
        when(adminService.listProviders()).thenReturn(List.of(new ProviderStatusDTO(
                "audd", ProviderCapability.RECOGNITION, false, 100, false, List.of("api-key"),
                CircuitState.CLOSED, false, null, null, null)));
        service = new SettingsService(repository, adminService, registry, providerProperties,
                new ObjectMapper(), environment, new ProviderRuntimeState());
    }

    @Test
    void getUsesDefaultsAndNeverExposesSecrets() {
        when(repository.findUserSetting("user-1")).thenReturn(Optional.empty());

        SettingsService.SettingsView view = service.get("user-1");

        assertEquals("zh-CN", view.lyrics().language());
        assertTrue(view.lyrics().preferSynced());
        assertEquals(1, view.providers().size());
        assertEquals(List.of("api-key"), view.providers().get(0).missingConfigItems());
    }

    @Test
    void updatePersistsLyricsByUser() {
        when(repository.findUserSetting("user-1"))
                .thenReturn(Optional.of(new UserSettingRecord("user-1", "zh-TW", false)));

        service.update("user-1", new SettingsService.SettingsUpdateRequest(
                new SettingsService.LyricsUpdate("zh-TW", false), null));

        verify(repository).upsertUserSetting("user-1", "zh-TW", false, "argos", "zh-CN");
        verify(repository, never()).upsertAppSetting(anyString(), anyString());
    }

    @Test
    void updateProviderPersistsAndAppliesRuntimeSettings() {
        service.update("user-1", new SettingsService.SettingsUpdateRequest(null,
                List.of(new SettingsService.ProviderUpdate("audd", true, 90))));

        verify(repository).upsertAppSetting(org.mockito.ArgumentMatchers.eq(SettingsService.PROVIDER_OVERRIDES_KEY),
                anyString());
        ProviderProperties.ProviderSetting setting = providerProperties.settingFor("audd");
        assertTrue(setting.isEnabled());
        assertEquals(90, setting.getPriority());
    }

    @Test
    void rejectsInvalidSettings() {
        assertThrows(InvalidRequestException.class, () -> service.update("user-1",
                new SettingsService.SettingsUpdateRequest(new SettingsService.LyricsUpdate(" ", true), null)));
        assertThrows(InvalidRequestException.class, () -> service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null,
                        List.of(new SettingsService.ProviderUpdate("unknown", true, 10)))));
        assertThrows(InvalidRequestException.class, () -> service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null,
                        List.of(new SettingsService.ProviderUpdate("audd", true, 0)))));
        verify(repository, never()).upsertUserSetting(anyString(), anyString(), anyBoolean(),
                anyString(), anyString());
    }

    @Test
    void mockProviderCannotBeEnabledOutsideLocalOrTestProfile() {
        environment.setActiveProfiles("mvp");
        when(registry.find("mock-recognition")).thenReturn(Optional.of(mock(MusicProvider.class)));

        assertThrows(InvalidRequestException.class, () -> service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null,
                        List.of(new SettingsService.ProviderUpdate("mock-recognition", true, 999)))));
        assertFalse(providerProperties.settingFor("mock-recognition").isEnabled());
    }

    @Test
    void storedOverridesAreAppliedOnBootstrap() {
        when(repository.findAppSetting(SettingsService.PROVIDER_OVERRIDES_KEY))
                .thenReturn(Optional.of("{\"audd\":{\"enabled\":true,\"priority\":80}}"));

        service.applyStoredProviderOverrides();

        assertTrue(providerProperties.settingFor("audd").isEnabled());
        assertEquals(80, providerProperties.settingFor("audd").getPriority());
    }

    @Test
    void updateTranslationPersistsProviderAndTargetLanguage() {
        when(repository.findUserSetting("user-1"))
                .thenReturn(Optional.of(new UserSettingRecord("user-1", "zh-CN", true, "argos", "en")),
                        Optional.of(new UserSettingRecord("user-1", "zh-CN", true, "deepl", "ja-JP")));

        SettingsService.SettingsView view = service.update("user-1", new SettingsService.SettingsUpdateRequest(
                null, null, new SettingsService.TranslationUpdate("deepl", "ja-JP", null)));

        verify(repository).upsertUserSetting("user-1", "zh-CN", true, "deepl", "ja-JP");
        assertEquals("deepl", view.translation().provider());
        assertEquals("ja-JP", view.translation().targetLanguage());
        assertFalse(view.translation().deeplKeyConfigured());
    }

    @Test
    void deeplKeyIsWriteOnlyAndAppliedToProviderProperties() {
        when(repository.findUserSetting("user-1")).thenReturn(Optional.empty());

        SettingsService.SettingsView view = service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null, null,
                        new SettingsService.TranslationUpdate("deepl", "zh-CN", "test-secret-key")));

        verify(repository).upsertAppSetting(org.mockito.ArgumentMatchers.eq(SettingsService.DEEPL_API_KEY_APP_SETTING),
                anyString());
        assertEquals("test-secret-key", providerProperties.settingFor("deepl").getApiKey());
        assertTrue(view.translation().deeplKeyConfigured());
        assertFalse(view.toString().contains("test-secret-key"));
    }

    @Test
    void rejectsInvalidTranslationSettings() {
        assertThrows(InvalidRequestException.class, () -> service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null, null,
                        new SettingsService.TranslationUpdate("mock-translation", "en", null))));
        assertThrows(InvalidRequestException.class, () -> service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null, null,
                        new SettingsService.TranslationUpdate("argos", " ", null))));
        assertThrows(InvalidRequestException.class, () -> service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null, null,
                        new SettingsService.TranslationUpdate("deepl", "en", "bad\nkey"))));
    }

    @Test
    void storedDeeplKeyIsRestoredOnBootstrap() {
        when(repository.findAppSetting(SettingsService.DEEPL_API_KEY_APP_SETTING))
                .thenReturn(Optional.of("\"stored-deepl-key\""));

        service.applyStoredProviderOverrides();

        assertEquals("stored-deepl-key", providerProperties.settingFor("deepl").getApiKey());
    }

    @Test
    void auddKeyIsWriteOnlyAndAppliedToProviderProperties() {
        when(repository.findUserSetting("user-1")).thenReturn(Optional.empty());
        when(registry.find("audd")).thenReturn(Optional.of(mock(MusicProvider.class)));

        SettingsService.SettingsView view = service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null, null, null, null,
                        new SettingsService.RecognitionUpdate("audd-test-key")));

        verify(repository).upsertAppSetting(org.mockito.ArgumentMatchers.eq(SettingsService.AUDD_API_KEY_APP_SETTING),
                anyString());
        assertEquals("audd-test-key", providerProperties.settingFor("audd").getApiKey());
        assertTrue(view.recognition().apiKeyConfigured());
        assertFalse(view.toString().contains("audd-test-key"));
    }

    @Test
    void invalidAiModelDoesNotApplyProviderOverrides() {
        assertThrows(InvalidRequestException.class, () -> service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null,
                        List.of(new SettingsService.ProviderUpdate("audd", true, 90)),
                        null, new SettingsService.AiLyricsUpdate(false, "", "", null), null)));

        assertFalse(providerProperties.settingFor("audd").isEnabled());
        verify(repository, never()).upsertAppSetting(
                org.mockito.ArgumentMatchers.eq(SettingsService.PROVIDER_OVERRIDES_KEY), anyString());
    }

    @Test
    void rejectsInvalidAuddKey() {
        assertThrows(InvalidRequestException.class, () -> service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null, null, null, null,
                        new SettingsService.RecognitionUpdate("bad\nkey"))));
        assertThrows(InvalidRequestException.class, () -> service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null, null, null, null,
                        new SettingsService.RecognitionUpdate("x".repeat(513)))));
    }

    @Test
    void auddKeyEnablesProviderEvenWhenRequestCarriesStaleDisabledSnapshot() {
        when(repository.findUserSetting("user-1")).thenReturn(Optional.empty());

        SettingsService.SettingsView view = service.update("user-1",
                new SettingsService.SettingsUpdateRequest(null,
                        List.of(new SettingsService.ProviderUpdate("audd", false, 100)),
                        null, null, new SettingsService.RecognitionUpdate("audd-test-key")));

        assertTrue(providerProperties.settingFor("audd").isEnabled());
        assertTrue(view.recognition().providerEnabled());
        verify(repository).upsertAppSetting(org.mockito.ArgumentMatchers.eq(SettingsService.PROVIDER_OVERRIDES_KEY),
                org.mockito.ArgumentMatchers.contains("\"enabled\":true"));
    }

    @Test
    void auddStaysDisabledWhenExplicitlyDisabledWithoutNewToken() {
        when(repository.findUserSetting("user-1")).thenReturn(Optional.empty());
        providerProperties.getEntries().computeIfAbsent("audd", key -> new ProviderProperties.ProviderSetting())
                .setEnabled(true);

        service.update("user-1", new SettingsService.SettingsUpdateRequest(null,
                List.of(new SettingsService.ProviderUpdate("audd", false, 100))));

        assertFalse(providerProperties.settingFor("audd").isEnabled());
    }

    @Test
    void storedAuddKeyIsRestoredOnBootstrap() {
        when(repository.findAppSetting(SettingsService.AUDD_API_KEY_APP_SETTING))
                .thenReturn(Optional.of("\"stored-aud-key\""));

        service.applyStoredProviderOverrides();

        assertEquals("stored-aud-key", providerProperties.settingFor("audd").getApiKey());
    }
}
