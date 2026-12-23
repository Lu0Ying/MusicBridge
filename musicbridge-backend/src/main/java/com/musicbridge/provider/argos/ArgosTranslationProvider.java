package com.musicbridge.provider.argos;

import com.musicbridge.common.RequestContext;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.dto.SourceRef;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.health.ProviderConfigStatus;
import com.musicbridge.provider.health.ProviderHealth;
import com.musicbridge.provider.translation.TranslationProvider;
import com.musicbridge.provider.translation.TranslationRequest;
import com.musicbridge.provider.translation.TranslationResult;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.List;
import java.util.Locale;

/**
 * Argos 离线翻译 Provider（默认主路径）：语言模型不可用时明确返回 MODEL_MISSING，不伪造译文。
 */
@Component
public class ArgosTranslationProvider implements TranslationProvider {

    public static final String PROVIDER_ID = "argos";

    private final ArgosTranslateClient client;
    private final Clock clock;

    public ArgosTranslationProvider(ArgosTranslateClient client, Clock clock) {
        this.client = client;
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
        String source = normalizeLanguage(request.sourceLanguage());
        String target = normalizeLanguage(request.targetLanguage());
        if (source == null || target == null) {
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.UNSUPPORTED_INPUT,
                    "不支持的语言代码", null, "UNSUPPORTED_LANGUAGE_PAIR", null, null, null);
        }
        if (source.equals(target)) {
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.UNSUPPORTED_INPUT,
                    "源语言与目标语言相同", null, "UNSUPPORTED_LANGUAGE_PAIR", null, null, null);
        }
        ArgosModelStatus status = client.status(source, target);
        if (!status.available()) {
            String reason = status.reason() == null || status.reason().isBlank()
                    ? "MODEL_MISSING" : status.reason();
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.UNSUPPORTED_INPUT,
                    status.detail() == null ? "缺少 Argos 语言模型" : status.detail(),
                    null, reason, null, null, null);
        }
        List<String> translated = client.translate(request.lines(), source, target);
        if (translated == null || translated.size() != request.lines().size()) {
            throw ProviderException.temporary(PROVIDER_ID, "Argos 翻译结果行数不一致", null);
        }
        return new TranslationResult(translated, request.sourceLanguage(), request.targetLanguage(),
                PROVIDER_ID, new SourceRef(PROVIDER_ID, null, "ARGOS_OFFLINE", clock.instant()));
    }

    /** 将 BCP-47 语言代码归一为 Argos 使用的两位 ISO 639-1 代码 */
    static String normalizeLanguage(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.equals("und") || value.equals("auto")) {
            return null;
        }
        String code = value.length() >= 2 ? value.substring(0, 2) : value;
        return code.matches("[a-z]{2}") ? code : null;
    }

    @Override
    public ProviderConfigStatus checkConfig() {
        return ProviderConfigStatus.ok();
    }

    @Override
    public ProviderHealth probeHealth() {
        return ProviderHealth.unknown("Argos 离线翻译，首次调用时检查语言模型");
    }
}
