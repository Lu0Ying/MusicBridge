package com.musicbridge.config;

import com.musicbridge.common.RequestContext;
import com.musicbridge.provider.MusicProvider;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.health.ProviderConfigStatus;
import com.musicbridge.provider.health.ProviderHealth;
import com.musicbridge.provider.recognition.DefaultRecognitionCapabilities;
import com.musicbridge.provider.recognition.RecognitionCapabilities;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.provider.recognition.RecognitionProvider;
import com.musicbridge.provider.recognition.RecognitionRequest;
import com.musicbridge.provider.recognition.RecognitionResult;
import com.musicbridge.provider.registry.ProviderRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.env.MockEnvironment;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 仓库内 application.yml 的真实绑定结果：优先级与成本语义必须有行为证据。
 */
class ProviderConfigurationBindingTest {

    private ApplicationContextRunner runner(String profile) {
        return new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues("spring.profiles.active=" + profile)
                .withUserConfiguration(PropertiesConfig.class);
    }

    @Test
    void shippedConfigKeepsAuddAheadOfAcrcloudWhenBothEnabled() {
        runner("test").run(context -> {
            ProviderProperties properties = context.getBean(ProviderProperties.class);

            assertEquals(100, properties.settingFor("audd").getPriority());
            assertEquals(110, properties.settingFor("acrcloud").getPriority(),
                    "ACRCloud 作为备选必须排在 AudD 之后，否则同开时会抢先");
            assertTrue(properties.settingFor("audd").getPriority()
                    < properties.settingFor("acrcloud").getPriority());
            assertFalse(properties.settingFor("audd").isEnabled(), "真实 Provider 默认关闭");
            assertFalse(properties.settingFor("acrcloud").isEnabled(), "真实 Provider 默认关闭");

            // 行为证据：用真实绑定值构造注册表，确认两者同开时 AudD 先被选中
            properties.settingFor("audd").setEnabled(true);
            properties.settingFor("acrcloud").setEnabled(true);
            ProviderRegistry registry = new ProviderRegistry(
                    List.of(fake("audd"), fake("acrcloud")), properties, new MockEnvironment());

            List<String> order = registry.enabledCandidates(ProviderCapability.RECOGNITION).stream()
                    .map(MusicProvider::id).toList();
            assertEquals(List.of("audd", "acrcloud"), order);
        });
    }

    @Test
    void shippedConfigExpressesKnownCostAndDefaultsToUnknown() {
        runner("test").run(context -> {
            ProviderProperties properties = context.getBean(ProviderProperties.class);

            assertEquals(0, new BigDecimal("0.005").compareTo(properties.settingFor("audd").getCostPerUnit()),
                    "AudD 单价沿用调研结论 $5/1,000");
            assertNull(new ProviderProperties.ProviderSetting().getCostPerUnit(),
                    "未显式配置单价必须表示未知，而不是 0");
            assertEquals(0, BigDecimal.ZERO.compareTo(properties.settingFor("acrcloud").getCostPerUnit()),
                    "ACRCloud 价格未核实；当前显式 0 仅表示占位，接入前必须复核");
        });
    }

    @Test
    void localProfileDisablesMockRecognitionByDefaultAndKeepsRealProvidersDisabled() {
        runner("local").run(context -> {
            ProviderProperties properties = context.getBean(ProviderProperties.class);

            assertFalse(properties.settingFor("mock-recognition").isEnabled(),
                    "local profile 默认关闭 Mock 识别，避免 AudD 无匹配时被固定样本覆盖");
            assertTrue(properties.settingFor("mock-metadata").isEnabled(),
                    "其余 Mock 仍按原 local 配置保留，且可按显式配置启用");
            assertFalse(properties.settingFor("audd").isEnabled(), "真实 Provider 在演示环境仍默认关闭");
            assertFalse(properties.settingFor("acrcloud").isEnabled());
            assertTrue(properties.settingFor("audd").getPriority()
                            < properties.settingFor("mock-recognition").getPriority(),
                    "显式启用 Mock 后 AudD 仍优先于 Mock");
        });
    }

    @Test
    void localProfileAllowsExplicitlyEnablingMockRecognition() {
        runner("local")
                .withPropertyValues("musicbridge.providers.entries.mock-recognition.enabled=true")
                .run(context -> {
                    ProviderProperties properties = context.getBean(ProviderProperties.class);
                    assertTrue(properties.settingFor("mock-recognition").isEnabled(),
                            "显式配置仍可打开 Mock Provider，供开发/演示使用");
                });
    }

    @Test
    void mvpProfileDisablesMockAndKeepsAuddOffWithoutExplicitEnable() {
        runner("mvp").run(context -> {
            ProviderProperties properties = context.getBean(ProviderProperties.class);

            assertFalse(properties.settingFor("mock-recognition").isEnabled(), "mvp 下 Mock 必须保持关闭");
            assertFalse(properties.settingFor("mock-metadata").isEnabled());
            assertFalse(properties.settingFor("mock-lyrics").isEnabled());
            assertFalse(properties.settingFor("mock-translation").isEnabled());
            assertFalse(properties.settingFor("mock-transliteration").isEnabled());
            assertFalse(properties.settingFor("audd").isEnabled(),
                    "未设置 AUDD_RECOGNITION_ENABLED 时 AudD 保持 disabled");
        });
    }

    @Test
    void mvpProfileEnablesAuddOnlyThroughEnvironmentFlag() {
        runner("mvp").withPropertyValues("AUDD_RECOGNITION_ENABLED=true").run(context -> {
            ProviderProperties properties = context.getBean(ProviderProperties.class);

            assertTrue(properties.settingFor("audd").isEnabled(), "环境变量显式启用后 AudD 为 enabled");
            String apiKey = properties.settingFor("audd").getApiKey();
            assertTrue(apiKey == null || apiKey.isBlank(),
                    "未提供 AUDD_API_KEY 时必须保持缺省（空），由注册表排除选路");
            assertFalse(properties.settingFor("mock-recognition").isEnabled(), "启用 AudD 不得顺带放行 Mock");
        });
    }

    /**
     * M2 的两个元数据源默认关闭，只能通过环境变量显式启用；
     * 未启用时 enrich 必须落到 503 METADATA_UNAVAILABLE，而不是静默出网。
     */
    @Test
    void metadataProvidersDefaultDisabledAndEnabledOnlyThroughEnvironmentFlag() {
        runner("mvp").run(context -> {
            ProviderProperties properties = context.getBean(ProviderProperties.class);

            assertFalse(properties.settingFor("musicbrainz").isEnabled(),
                    "未设置 MUSICBRAINZ_ENABLED 时 MusicBrainz 保持 disabled");
            assertFalse(properties.settingFor("itunes").isEnabled(),
                    "未设置 ITUNES_ENABLED 时 iTunes 保持 disabled");
            assertTrue(properties.settingFor("musicbrainz").getPriority()
                            < properties.settingFor("itunes").getPriority(),
                    "MusicBrainz 是元数据主源，优先级必须高于 iTunes");
        });

        runner("mvp")
                .withPropertyValues("MUSICBRAINZ_ENABLED=true", "ITUNES_ENABLED=true")
                .run(context -> {
                    ProviderProperties properties = context.getBean(ProviderProperties.class);

                    assertTrue(properties.settingFor("musicbrainz").isEnabled(), "环境变量显式启用后生效");
                    assertTrue(properties.settingFor("itunes").isEnabled(), "环境变量显式启用后生效");
                    assertEquals("https://musicbrainz.org/ws/2",
                            properties.settingFor("musicbrainz").getBaseUrl());
                    assertEquals("https://itunes.apple.com", properties.settingFor("itunes").getBaseUrl());
                });
    }

    @Test
    void lrclibLyricsProviderEnabledByDefaultWithoutKeyAndLocalMockLyricsDisabled() {
        runner("mvp").run(context -> {
            ProviderProperties properties = context.getBean(ProviderProperties.class);
            assertTrue(properties.settingFor("lrclib").isEnabled(), "LRCLIB 免费无 Key，默认启用");
            assertEquals("https://lrclib.net/api", properties.settingFor("lrclib").getBaseUrl());
        });
        runner("local").run(context -> {
            ProviderProperties properties = context.getBean(ProviderProperties.class);
            assertFalse(properties.settingFor("mock-lyrics").isEnabled(),
                    "M4 起 local 禁止 Mock 歌词兜底冒充真实歌词");
            assertTrue(properties.settingFor("lrclib").isEnabled());
        });
    }

    @Test
    void m5TranslationAndTransliterationProvidersDefaultConfig() {
        runner("mvp").run(context -> {
            ProviderProperties properties = context.getBean(ProviderProperties.class);
            assertTrue(properties.settingFor("argos").isEnabled(), "Argos 为默认离线翻译主路径");
            assertFalse(properties.settingFor("deepl").isEnabled(), "DeepL 默认关闭");
            assertEquals("https://api-free.deepl.com", properties.settingFor("deepl").getBaseUrl());
            assertFalse(properties.settingFor("deepl").getApiKey() != null
                    && !properties.settingFor("deepl").getApiKey().isBlank(), "DeepL 默认无 Key");
            assertTrue(properties.settingFor("icu4j").isEnabled(), "本地音译 Provider 默认启用");
        });
    }

    @Test
    void m6ArchiveOrgDownloadProviderDefaultConfig() {
        runner("mvp").run(context -> {
            ProviderProperties properties = context.getBean(ProviderProperties.class);
            assertTrue(properties.settingFor("archiveorg").isEnabled(), "Internet Archive 公开接口免费无 Key，默认启用");
            assertEquals("https://archive.org", properties.settingFor("archiveorg").getBaseUrl());
        });
    }

    @Test
    void m7AiLyricsProviderDefaultDisabledAndNoKey() {
        runner("mvp").run(context -> {
            ProviderProperties properties = context.getBean(ProviderProperties.class);
            assertFalse(properties.settingFor("openai-compatible").isEnabled(),
                    "AI 歌词草稿 Provider 默认关闭");
            String key = properties.settingFor("openai-compatible").getApiKey();
            assertTrue(key == null || key.isBlank(), "默认不得包含任何模型服务 API Key");
            assertEquals("", properties.settingFor("openai-compatible").getBaseUrl());
            assertEquals("", properties.settingFor("openai-compatible").getModel());
        });
    }

    private static RecognitionProvider fake(String id) {
        return new RecognitionProvider() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public ProviderCapability capability() {
                return ProviderCapability.RECOGNITION;
            }

            @Override
            public RecognitionCapabilities capabilities() {
                return new DefaultRecognitionCapabilities(Set.of(RecognitionInputType.RAW_AUDIO), false, false, false);
            }

            @Override
            public RecognitionResult recognize(RecognitionRequest request, RequestContext ctx) {
                return new RecognitionResult(List.of(), id, java.time.Instant.now());
            }

            @Override
            public ProviderConfigStatus checkConfig() {
                return ProviderConfigStatus.ok();
            }

            @Override
            public ProviderHealth probeHealth() {
                return ProviderHealth.unknown("test");
            }
        };
    }

    @Configuration
    @EnableConfigurationProperties(ProviderProperties.class)
    static class PropertiesConfig {
    }
}
