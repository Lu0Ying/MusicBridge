package com.musicbridge.provider.transliteration;

import com.musicbridge.common.RequestContext;
import com.musicbridge.provider.error.ProviderException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 本地音译 Provider：中文拼音、日文罗马音、空行与缺少方案处理。
 */
class Icu4jTransliterationProviderTest {

    private static final RequestContext CTX = RequestContext.withBudget("user-1", 2, 1);
    private final Icu4jTransliterationProvider provider = new Icu4jTransliterationProvider(
            Clock.fixed(Instant.parse("2026-12-24T00:00:00Z"), ZoneOffset.UTC));

    @Test
    void chinesePinyinKeepsLineCountAndReadsHan() {
        TransliterationResult result = provider.transliterate(new TransliterationRequest(
                List.of("晴天", "故事的小黄花", ""), "zh-CN", TransliterationScheme.PINYIN), CTX);

        assertEquals(3, result.lines().size());
        assertEquals("qing tian", result.lines().get(0));
        assertEquals("gu shi de xiao huang hua", result.lines().get(1));
        assertEquals("", result.lines().get(2));
        assertEquals(TransliterationScheme.PINYIN, result.scheme());
        assertEquals("icu4j", result.providerId());
        assertEquals("icu4j", result.source().provider());
    }

    @Test
    void japaneseRomajiUsesKuromojiReadingAndIcuRomanization() {
        TransliterationResult result = provider.transliterate(new TransliterationRequest(
                List.of("日本語", "君の名は"), "ja-JP", TransliterationScheme.ROMAJI), CTX);

        assertEquals(2, result.lines().size());
        assertEquals("nihongo", result.lines().get(0));
        assertEquals("kimi no na wa", result.lines().get(1));
        assertEquals(TransliterationScheme.ROMAJI, result.scheme());
    }

    @Test
    void missingSchemeFailsExplicitly() {
        ProviderException error = assertThrows(ProviderException.class,
                () -> provider.transliterate(new TransliterationRequest(List.of("晴天"), "zh", null), CTX));
        assertEquals("UNSUPPORTED_TRANSLITERATION", error.providerErrorCode());
    }

    @Test
    void providerConfigIsAlwaysReadyLocally() {
        assertTrue(provider.checkConfig().ready());
    }
}
