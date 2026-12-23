package com.musicbridge.provider.transliteration;

import com.atilika.kuromoji.ipadic.Token;
import com.atilika.kuromoji.ipadic.Tokenizer;
import com.ibm.icu.text.Transliterator;
import com.musicbridge.common.RequestContext;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.dto.SourceRef;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.health.ProviderConfigStatus;
import com.musicbridge.provider.health.ProviderHealth;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

/**
 * 本地音译 Provider：
 * <ul>
 *   <li>中文 PINYIN：ICU4J Han-Latin + Latin-ASCII 去声调；</li>
 *   <li>日文 ROMAJI：Kuromoji 分词读音（片假名）+ ICU4J Katakana-Latin；</li>
 *   <li>模型/分词器与转写器只初始化一次并复用；不支持的语言由服务层在上游拒绝。</li>
 * </ul>
 */
@Component
public class Icu4jTransliterationProvider implements TransliterationProvider {

    public static final String PROVIDER_ID = "icu4j";

    private final Clock clock;
    private final ThreadLocal<Transliterator> pinyinTransliterator;
    private final ThreadLocal<Transliterator> romajiTransliterator;
    private volatile Tokenizer tokenizer;

    public Icu4jTransliterationProvider(Clock clock) {
        this.clock = clock;
        this.pinyinTransliterator = ThreadLocal.withInitial(
                () -> Transliterator.getInstance("Han-Latin; Latin-ASCII"));
        this.romajiTransliterator = ThreadLocal.withInitial(
                () -> Transliterator.getInstance("Katakana-Latin; Latin-ASCII"));
    }

    @Override
    public String id() {
        return PROVIDER_ID;
    }

    @Override
    public ProviderCapability capability() {
        return ProviderCapability.TRANSLITERATION;
    }

    @Override
    public TransliterationResult transliterate(TransliterationRequest request, RequestContext ctx) {
        if (request.scheme() == null) {
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.UNSUPPORTED_INPUT,
                    "缺少音译方案", null, "UNSUPPORTED_TRANSLITERATION", null, null, null);
        }
        List<String> result = new ArrayList<>();
        for (String line : request.lines()) {
            if (line == null || line.isBlank()) {
                result.add("");
                continue;
            }
            if (request.scheme() == TransliterationScheme.PINYIN) {
                result.add(pinyin(line));
            } else {
                result.add(romaji(line));
            }
        }
        return new TransliterationResult(result, request.scheme(), PROVIDER_ID,
                new SourceRef(PROVIDER_ID, null, "ICU4J_KUROMOJI", clock.instant()));
    }

    private String pinyin(String line) {
        String value = pinyinTransliterator.get().transliterate(line);
        return value == null ? "" : value.replaceAll("\\s+", " ").trim();
    }

    private String romaji(String line) {
        Tokenizer actual = tokenizer;
        if (actual == null) {
            synchronized (this) {
                if (tokenizer == null) {
                    tokenizer = new Tokenizer();
                }
                actual = tokenizer;
            }
        }
        Transliterator transliterator = romajiTransliterator.get();
        StringBuilder builder = new StringBuilder();
        for (Token token : actual.tokenize(line)) {
            String reading = token.getPronunciation();
            if (reading == null || reading.isBlank() || "*".equals(reading)) {
                reading = token.getReading();
            }
            if (reading == null || reading.isBlank() || "*".equals(reading)) {
                reading = token.getSurface();
            }
            String value = transliterator.transliterate(reading);
            if (value == null || value.isBlank()) {
                continue;
            }
            if (builder.length() > 0 && needsSpace(builder.charAt(builder.length() - 1), value.charAt(0))) {
                builder.append(' ');
            }
            builder.append(value);
        }
        return builder.toString()
                .replaceAll("\\s+([,.!?;:，。！？；：])", "$1")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static boolean needsSpace(char previous, char next) {
        if (Character.isWhitespace(previous) || Character.isWhitespace(next)) {
            return false;
        }
        return Character.isLetterOrDigit(previous) && Character.isLetterOrDigit(next);
    }

    @Override
    public ProviderConfigStatus checkConfig() {
        return ProviderConfigStatus.ok();
    }

    @Override
    public ProviderHealth probeHealth() {
        return ProviderHealth.ok("本地离线音译不发起外部请求");
    }
}
