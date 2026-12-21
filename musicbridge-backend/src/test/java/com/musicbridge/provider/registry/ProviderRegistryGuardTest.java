package com.musicbridge.provider.registry;

import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.mock.MockRecognitionProvider;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Mock 环境守卫：只有 local/test 允许启用 mock-*，其余 profile 启动即失败。
 */
class ProviderRegistryGuardTest {

    @Test
    void remoteProfileRejectsEnabledMockProvider() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> new ProviderRegistry(List.of(new MockRecognitionProvider()),
                        propertiesWithMockEnabled(), environment("remote")));
        assertTrue(error.getMessage().contains("仅 local/test"));
        assertTrue(error.getMessage().contains("mock-recognition"));
    }

    @Test
    void prodProfileRejectsEnabledMockProvider() {
        assertThrows(IllegalStateException.class,
                () -> new ProviderRegistry(List.of(new MockRecognitionProvider()),
                        propertiesWithMockEnabled(), environment("prod")));
    }

    @Test
    void missingProfileRejectsEnabledMockProvider() {
        assertThrows(IllegalStateException.class,
                () -> new ProviderRegistry(List.of(new MockRecognitionProvider()),
                        propertiesWithMockEnabled(), new MockEnvironment()));
    }

    @Test
    void mixedLocalAndRemoteRejectsEnabledMockProvider() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("local", "remote");
        assertThrows(IllegalStateException.class,
                () -> new ProviderRegistry(List.of(new MockRecognitionProvider()),
                        propertiesWithMockEnabled(), environment));
    }

    @Test
    void localProfileAllowsMockAndSelectsIt() {
        ProviderRegistry registry = new ProviderRegistry(List.of(new MockRecognitionProvider()),
                propertiesWithMockEnabled(), environment("local"));

        assertEquals(1, registry.enabledCandidates(ProviderCapability.RECOGNITION).size());
    }

    @Test
    void testProfileAllowsMock() {
        ProviderRegistry registry = new ProviderRegistry(List.of(new MockRecognitionProvider()),
                propertiesWithMockEnabled(), environment("test"));

        assertEquals(1, registry.enabledCandidates(ProviderCapability.RECOGNITION).size());
    }

    @Test
    void mvpProfileRejectsEnabledMockProvider() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> new ProviderRegistry(List.of(new MockRecognitionProvider()),
                        propertiesWithMockEnabled(), environment("mvp")));
        assertTrue(error.getMessage().contains("仅 local/test"),
                "mvp 不在允许名单内，误开 Mock 必须启动失败");
    }

    @Test
    void mvpProfileWithoutEnabledMockHasNoRecognitionProvider() {
        ProviderRegistry registry = new ProviderRegistry(List.of(new MockRecognitionProvider()),
                new ProviderProperties(), environment("mvp"));

        assertTrue(registry.enabledCandidates(ProviderCapability.RECOGNITION).isEmpty());
    }

    @Test
    void remoteProfileWithoutEnabledMockHasNoRecognitionProvider() {
        ProviderRegistry registry = new ProviderRegistry(List.of(new MockRecognitionProvider()),
                new ProviderProperties(), environment("remote"));

        assertTrue(registry.enabledCandidates(ProviderCapability.RECOGNITION).isEmpty());
    }

    private ProviderProperties propertiesWithMockEnabled() {
        ProviderProperties properties = new ProviderProperties();
        ProviderProperties.ProviderSetting setting = new ProviderProperties.ProviderSetting();
        setting.setEnabled(true);
        setting.setPriority(999);
        properties.getEntries().put(MockRecognitionProvider.PROVIDER_ID, setting);
        return properties;
    }

    private MockEnvironment environment(String profile) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profile);
        return environment;
    }
}
