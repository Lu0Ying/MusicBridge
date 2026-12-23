package com.musicbridge.provider.deepl;

import com.musicbridge.common.RequestContext;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.dto.SourceRef;
import com.musicbridge.provider.health.ProviderConfigStatus;
import com.musicbridge.provider.health.ProviderHealth;
import com.musicbridge.provider.translation.TranslationProvider;
import com.musicbridge.provider.translation.TranslationRequest;
import com.musicbridge.provider.translation.TranslationResult;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.List;

/**
 * DeepL 在线翻译 Provider：默认关闭，必须由用户显式启用并配置 API Key 后才参与调用。
 */
@Component
public class DeeplTranslationProvider implements TranslationProvider {

    public static final String PROVIDER_ID = "deepl";

    private final DeeplApiClient client;
    private final ProviderProperties properties;
    private final Clock clock;

    public DeeplTranslationProvider(DeeplApiClient client, ProviderProperties properties, Clock clock) {
        this.client = client;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public String id() {
        return PROVIDER_ID;
    }

    @Override
    public ProviderCapability capability() {
        return ProviderCapability.TRANSLATION;
    }

    @Override
    public TranslationResult translate(TranslationRequest request, RequestContext ctx) {
        List<String> translated = client.translate(request.lines(),
                request.sourceLanguage(), request.targetLanguage());
        if (translated == null || translated.size() != request.lines().size()) {
            throw com.musicbridge.provider.error.ProviderException.temporary(PROVIDER_ID,
                    "DeepL 翻译结果行数不一致", null);
        }
        return new TranslationResult(translated, request.sourceLanguage(), request.targetLanguage(),
                PROVIDER_ID, new SourceRef(PROVIDER_ID, null, "DEEPL_API", clock.instant()));
    }

    @Override
    public ProviderConfigStatus checkConfig() {
        String apiKey = properties.settingFor(PROVIDER_ID).getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            return ProviderConfigStatus.missing("api-key");
        }
        return ProviderConfigStatus.ok();
    }

    @Override
    public ProviderHealth probeHealth() {
        return ProviderHealth.unknown("DeepL 在线翻译，需用户主动启用并配置 API Key");
    }
}
