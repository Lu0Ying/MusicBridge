package com.musicbridge.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.MusicProvider;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.acrcloud.AcrCloudApiClient;
import com.musicbridge.provider.acrcloud.AcrCloudApiResponse;
import com.musicbridge.provider.acrcloud.AcrCloudRecognitionProvider;
import com.musicbridge.provider.acrcloud.AcrCloudTestSupport;
import com.musicbridge.provider.admin.ProviderAdminService;
import com.musicbridge.provider.audd.AuddApiResponse;
import com.musicbridge.provider.audd.AuddRecognitionProvider;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.manager.ProviderCallExecutor;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.manager.ProviderRuntimeState;
import com.musicbridge.provider.mock.MockRecognitionProvider;
import com.musicbridge.provider.observability.InMemoryProviderCallLogRecorder;
import com.musicbridge.provider.recognition.RecognitionResult;
import com.musicbridge.provider.registry.ProviderRegistry;
import com.musicbridge.web.InvalidRequestException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.CLOCK;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.FAKE_AUDD_TOKEN;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.defaultClipSource;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.enable;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.managerOf;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.rawRequest;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.taskContext;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * ACRCloud 桌面配置保存、重启恢复、密钥隔离与 AudD→ACRCloud 备用切换。
 * <p>全部使用假客户端与虚构凭据，不调用真实 AudD 或 ACRCloud。</p>
 */
class AcrCloudSettingsServiceTest {

    private static final String FAKE_KEY = "fake-acr-access-key";
    private static final String FAKE_SECRET = "fake-acr-access-secret";
    private static final String FAKE_HOST = "identify-cn-north-1.acrcloud.cn";
    private static final String ACR_SUCCESS = """
            {"status":{"code":0,"msg":"Success"},"metadata":{"music":[{
              "title":"晴天","artists":[{"name":"周杰伦"}],"album":{"name":"叶惠美"},
              "duration_ms":269000,"release_date":"2003-07-31","score":100,
              "acrid":"f34aa641057cd7ff2874212799cbd828","external_ids":{"isrc":["TWA120300001"]}
            }]}}
            """;

    private final InMemorySettingsRepository repository = new InMemorySettingsRepository();
    private ProviderProperties properties;
    private ProviderRuntimeState runtimeState;
    private ProviderRegistry registry;
    private SettingsService service;
    private ProviderCallExecutor callExecutor;
    private InMemoryProviderCallLogRecorder recorder;
    private final AtomicInteger auddCalls = new AtomicInteger();
    private final AtomicInteger acrCalls = new AtomicInteger();
    private final AtomicInteger mockCalls = new AtomicInteger();
    private volatile String auddBody = "{\"status\":\"success\",\"result\":null}";
    private volatile AcrCloudApiResponse acrResponse = new AcrCloudApiResponse(200, ACR_SUCCESS, null);

    @BeforeEach
    void setUp() {
        properties = new ProviderProperties();
        ProviderProperties.ProviderSetting audd = enable(properties, "audd", 100, 0);
        audd.setApiKey(FAKE_AUDD_TOKEN);
        enable(properties, AcrCloudRecognitionProvider.PROVIDER_ID, 110, 0);
        enable(properties, MockRecognitionProvider.PROVIDER_ID, 999, 0);
        runtimeState = new ProviderRuntimeState();
        recorder = new InMemoryProviderCallLogRecorder();
        callExecutor = new ProviderCallExecutor();
        registry = buildRegistry(properties);
        service = buildService(properties, registry);
    }

    @AfterEach
    void tearDown() {
        callExecutor.shutdown();
    }

    @Test
    void savesAcrCloudConfigAndNeverExposesSecrets() {
        SettingsService.SettingsView view = saveAcrCloud(true, FAKE_KEY, FAKE_SECRET, FAKE_HOST);

        assertTrue(view.acrCloud().enabled());
        assertTrue(view.acrCloud().configReady());
        assertTrue(view.acrCloud().accessKeyConfigured());
        assertTrue(view.acrCloud().accessSecretConfigured());
        assertEquals(FAKE_HOST, view.acrCloud().host());
        assertTrue(view.acrCloud().missingConfigItems().isEmpty());
        String json = json(view);
        assertFalse(json.contains(FAKE_KEY), "API 不得回显 Access Key");
        assertFalse(json.contains(FAKE_SECRET), "API 不得回显 Access Secret");
        assertEquals(jsonQuote(FAKE_KEY), repository.appSettings.get(SettingsService.ACRCLOUD_ACCESS_KEY_APP_SETTING));
        assertEquals(jsonQuote(FAKE_SECRET),
                repository.appSettings.get(SettingsService.ACRCLOUD_ACCESS_SECRET_APP_SETTING));
        assertEquals(jsonQuote(FAKE_HOST), repository.appSettings.get(SettingsService.ACRCLOUD_HOST_APP_SETTING));
    }

    @Test
    void restartRestoresSavedConfigAndKeepsAcrCloudRoutable() {
        saveAcrCloud(true, FAKE_KEY, FAKE_SECRET, FAKE_HOST);

        // 模拟重启：全新内存配置对象，仅从同一 app_setting 恢复
        ProviderProperties restartedProperties = new ProviderProperties();
        ProviderProperties.ProviderSetting audd = enable(restartedProperties, "audd", 100, 0);
        audd.setApiKey(FAKE_AUDD_TOKEN);
        enable(restartedProperties, AcrCloudRecognitionProvider.PROVIDER_ID, 110, 0);
        enable(restartedProperties, MockRecognitionProvider.PROVIDER_ID, 999, 0);
        ProviderRegistry restartedRegistry = buildRegistry(restartedProperties);
        SettingsService restartedService = buildService(restartedProperties, restartedRegistry);
        restartedService.applyStoredProviderOverrides();

        ProviderProperties.ProviderSetting acr = restartedProperties.settingFor("acrcloud");
        assertEquals(FAKE_KEY, acr.getApiKey());
        assertEquals(FAKE_SECRET, acr.getAccessSecret());
        assertEquals(FAKE_HOST, acr.getBaseUrl());
        assertTrue(acr.isEnabled());
        assertTrue(restartedService.get("user-1").acrCloud().enabled());
        assertTrue(restartedRegistry.enabledCandidates(ProviderCapability.RECOGNITION).stream()
                .anyMatch(provider -> AcrCloudRecognitionProvider.PROVIDER_ID.equals(provider.id())));
    }

    @Test
    void incompleteConfigCannotBeReportedAsEnabledAndBlankInputsKeepSavedSecrets() {
        SettingsService.SettingsView incomplete = saveAcrCloud(true, FAKE_KEY, "", FAKE_HOST);
        assertFalse(incomplete.acrCloud().enabled(), "缺少 Access Secret 时不得误报已启用");
        assertFalse(incomplete.acrCloud().configReady());
        assertTrue(incomplete.acrCloud().missingConfigItems().contains("access-secret"));

        SettingsService.SettingsView complete = saveAcrCloud(true, FAKE_KEY, FAKE_SECRET, FAKE_HOST);
        assertTrue(complete.acrCloud().enabled());

        SettingsService.SettingsView blank = saveAcrCloud(true, "   ", "  ", FAKE_HOST);
        assertTrue(blank.acrCloud().enabled());
        assertEquals(jsonQuote(FAKE_KEY), repository.appSettings.get(SettingsService.ACRCLOUD_ACCESS_KEY_APP_SETTING));
        assertEquals(jsonQuote(FAKE_SECRET),
                repository.appSettings.get(SettingsService.ACRCLOUD_ACCESS_SECRET_APP_SETTING));
    }

    @Test
    void disabledAcrCloudDoesNotJoinRecognitionRouting() {
        saveAcrCloud(true, FAKE_KEY, FAKE_SECRET, FAKE_HOST);
        SettingsService.SettingsView disabled = saveAcrCloud(false, null, null, FAKE_HOST);
        assertFalse(disabled.acrCloud().enabled());
        assertTrue(disabled.acrCloud().configReady(), "凭据仍在，只是用户关闭了开关");
        assertFalse(registry.enabledCandidates(ProviderCapability.RECOGNITION).stream()
                .anyMatch(provider -> AcrCloudRecognitionProvider.PROVIDER_ID.equals(provider.id())));
    }

    @Test
    void invalidAcrCloudFieldsAreRejected() {
        assertThrows(InvalidRequestException.class,
                () -> service.update("user-1", new SettingsService.SettingsUpdateRequest(null,
                        List.of(new SettingsService.ProviderUpdate("acrcloud", true, 110)),
                        null, null,
                        new SettingsService.RecognitionUpdate(null,
                                new SettingsService.AcrCloudUpdate(FAKE_KEY, FAKE_SECRET, "bad host")))));
        assertThrows(InvalidRequestException.class,
                () -> service.update("user-1", new SettingsService.SettingsUpdateRequest(null,
                        List.of(new SettingsService.ProviderUpdate("acrcloud", true, 110)),
                        null, null,
                        new SettingsService.RecognitionUpdate(null,
                                new SettingsService.AcrCloudUpdate("k".repeat(600), FAKE_SECRET, FAKE_HOST)))));
    }

    @Test
    void auddQuotaFallsBackToAcrCloudWhenConfiguredAndNeverToMock() {
        saveAcrCloud(true, FAKE_KEY, FAKE_SECRET, FAKE_HOST);
        auddBody = "{\"status\":\"error\",\"error\":{\"error_code\":902,\"error_message\":\"quota\"}}";
        ProviderManager manager = managerOf(properties, runtimeState, recorder, callExecutor, registry.all());

        RecognitionResult result = manager.recognize(rawRequest("clip-settings-fallback"),
                taskContext("task-settings-fallback"));

        assertEquals(AcrCloudRecognitionProvider.PROVIDER_ID, result.providerId());
        assertEquals("晴天", result.candidates().get(0).title());
        assertEquals(1, auddCalls.get());
        assertEquals(1, acrCalls.get());
        assertEquals(0, mockCalls.get());
    }

    @Test
    void acrCloudFailureDoesNotFallBackToMock() {
        saveAcrCloud(true, FAKE_KEY, FAKE_SECRET, FAKE_HOST);
        acrResponse = new AcrCloudApiResponse(200,
                "{\"status\":{\"code\":3001,\"msg\":\"Invalid Access Key\"}}", null);
        ProviderManager manager = managerOf(properties, runtimeState, recorder, callExecutor, registry.all());

        ProviderException error = assertThrows(ProviderException.class,
                () -> manager.recognize(rawRequest("clip-settings-acr-error"),
                        taskContext("task-settings-acr-error")));
        assertEquals(ProviderErrorCode.AUTH_INVALID, error.errorCode());
        assertEquals(1, acrCalls.get());
        assertEquals(0, mockCalls.get());
    }

    @Test
    void auddKeepsPriorityOverAcrCloud() {
        saveAcrCloud(true, FAKE_KEY, FAKE_SECRET, FAKE_HOST);
        auddBody = "{\"status\":\"success\",\"result\":{\"title\":\"Yesterday\",\"artist\":\"The Beatles\"}}";
        ProviderManager manager = managerOf(properties, runtimeState, recorder, callExecutor, registry.all());

        RecognitionResult result = manager.recognize(rawRequest("clip-settings-priority"),
                taskContext("task-settings-priority"));

        assertEquals("audd", result.providerId());
        assertTrue(properties.settingFor("audd").getPriority()
                < properties.settingFor(AcrCloudRecognitionProvider.PROVIDER_ID).getPriority());
        assertEquals(1, auddCalls.get());
        assertEquals(0, acrCalls.get());
    }

    private SettingsService.SettingsView saveAcrCloud(boolean enabled, String key, String secret, String host) {
        SettingsService.AcrCloudUpdate acrUpdate =
                new SettingsService.AcrCloudUpdate(key, secret, host);
        SettingsService.SettingsUpdateRequest request = new SettingsService.SettingsUpdateRequest(
                null, List.of(new SettingsService.ProviderUpdate("acrcloud", enabled, 110)),
                null, null, new SettingsService.RecognitionUpdate(null, acrUpdate));
        return service.update("user-1", request);
    }

    private ProviderRegistry buildRegistry(ProviderProperties props) {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("test");
        var auddProvider = new AuddRecognitionProvider(props,
                (token, name, type, bytes) -> {
                    auddCalls.incrementAndGet();
                    return new AuddApiResponse(200, auddBody, null);
                }, defaultClipSource(), new ObjectMapper(), CLOCK);
        AcrCloudApiClient acrClient = (key, secret, name, type, bytes) -> {
            acrCalls.incrementAndGet();
            return acrResponse;
        };
        var acrProvider = AcrCloudTestSupport.provider(props, acrClient, defaultClipSource());
        return new ProviderRegistry(List.of(auddProvider, acrProvider, new CountingMockProvider()),
                props, env);
    }

    private SettingsService buildService(ProviderProperties props, ProviderRegistry reg) {
        return new SettingsService(repository, mock(ProviderAdminService.class), reg, props,
                new ObjectMapper(), new MockEnvironment(), runtimeState);
    }

    private static String json(Object value) {
        try {
            return new ObjectMapper().writeValueAsString(value);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static String jsonQuote(String value) {
        return "\"" + value + "\"";
    }

    private final class CountingMockProvider extends MockRecognitionProvider {
        @Override
        public RecognitionResult recognize(com.musicbridge.provider.recognition.RecognitionRequest request,
                                           com.musicbridge.common.RequestContext ctx) {
            mockCalls.incrementAndGet();
            return super.recognize(request, ctx);
        }
    }

    private static final class InMemorySettingsRepository implements SettingsRepository {
        final Map<String, String> appSettings = new LinkedHashMap<>();
        private UserSettingRecord userSetting;

        @Override
        public Optional<UserSettingRecord> findUserSetting(String userId) {
            return Optional.ofNullable(userSetting);
        }

        @Override
        public void upsertUserSetting(String userId, String lyricsLanguage, boolean lyricsPreferSynced,
                                      String translationProvider, String translationLanguage) {
            userSetting = new UserSettingRecord(userId, lyricsLanguage, lyricsPreferSynced,
                    translationProvider, translationLanguage);
        }

        @Override
        public Optional<String> findAppSetting(String key) {
            return Optional.ofNullable(appSettings.get(key));
        }

        @Override
        public void upsertAppSetting(String key, String valueJson) {
            appSettings.put(key, valueJson);
        }
    }
}
