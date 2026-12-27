package com.musicbridge.provider.audd;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 校验运行 profile 中 Mock 识别的默认开关，防止 local 默认回落掩盖真实 AudD 无匹配。
 * <p>只读取仓库内的 application-local.yml / application-mvp.yml，不访问任何外部服务。</p>
 */
class AuddProfileConfigTest {

    private static final String MOCK_RECOGNITION = "musicbridge.providers.entries.mock-recognition.enabled";

    @Test
    void localProfileDisablesMockRecognitionByDefault() throws IOException {
        assertEquals("false", property("application-local.yml", MOCK_RECOGNITION));
    }

    @Test
    void mvpProfileDisablesAllMockProviders() throws IOException {
        List<String> sources = List.of("mock-recognition", "mock-metadata", "mock-lyrics",
                "mock-translation", "mock-transliteration");
        for (String provider : sources) {
            assertEquals("false",
                    property("application-mvp.yml", "musicbridge.providers.entries." + provider + ".enabled"),
                    "mvp profile 必须关闭 " + provider);
        }
    }

    private static String property(String resource, String key) throws IOException {
        List<PropertySource<?>> loaded = new YamlPropertySourceLoader()
                .load(resource, new ClassPathResource(resource));
        return loaded.stream()
                .map(source -> source.getProperty(key) == null ? null : String.valueOf(source.getProperty(key)))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }
}
