package com.musicbridge.provider.acrcloud;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.clips.ClipRepository;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.audd.AuddClipAudioSource;
import com.musicbridge.provider.audd.FileSystemAuddClipAudioSource;
import com.musicbridge.provider.registry.ProviderRegistry;
import com.musicbridge.security.TempFragmentService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.time.Clock;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * Spring 容器装配回归：验证 ACRCloud 客户端与 Provider 的构造注入，
 * 以及未配置 Host 时启动不失败（对应 5898def 引入的启动失败缺陷）。
 */
class AcrCloudSpringWiringTest {

    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues("spring.profiles.active=mvp")
                .withUserConfiguration(WiringConfig.class);
    }

    @Test
    void contextStartsWhenAcrCloudHostIsBlank() {
        runner().run(context -> {
            assertNull(context.getStartupFailure(), String.valueOf(context.getStartupFailure()));
            assertEquals(1, context.getBeanNamesForType(RestClientAcrCloudApiClient.class).length);
            AcrCloudRecognitionProvider provider = context.getBean(AcrCloudRecognitionProvider.class);
            assertFalse(provider.checkConfig().ready());
            assertTrue(provider.checkConfig().missingItems().contains("host"));
            assertTrue(context.getBean(ProviderRegistry.class)
                    .enabledCandidates(ProviderCapability.RECOGNITION).isEmpty());
        });
    }

    @Test
    void contextStartsAndRoutesWhenAcrCloudEnvConfigured() {
        runner().withPropertyValues(
                        "musicbridge.providers.entries.acrcloud.enabled=true",
                        "musicbridge.providers.entries.acrcloud.api-key=fake-access-key",
                        "musicbridge.providers.entries.acrcloud.access-secret=fake-access-secret",
                        "musicbridge.providers.entries.acrcloud.base-url=identify-cn-north-1.acrcloud.cn")
                .run(context -> {
                    assertNull(context.getStartupFailure(), String.valueOf(context.getStartupFailure()));
                    AcrCloudRecognitionProvider provider = context.getBean(AcrCloudRecognitionProvider.class);
                    assertTrue(provider.checkConfig().ready());
                    assertEquals(List.of(provider), context.getBean(ProviderRegistry.class)
                            .enabledCandidates(ProviderCapability.RECOGNITION));
                });
    }

    @Configuration
    @EnableConfigurationProperties(ProviderProperties.class)
    @Import({RestClientAcrCloudApiClient.class, AcrCloudRecognitionProvider.class,
            ProviderRegistry.class})
    static class WiringConfig {

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        ClipRepository clipRepository() {
            return mock(ClipRepository.class);
        }

        @Bean
        TempFragmentService tempFragmentService() {
            return mock(TempFragmentService.class);
        }

        @Bean
        AuddClipAudioSource auddClipAudioSource(ClipRepository clips, TempFragmentService fragments) {
            return new FileSystemAuddClipAudioSource(clips, fragments);
        }
    }
}
