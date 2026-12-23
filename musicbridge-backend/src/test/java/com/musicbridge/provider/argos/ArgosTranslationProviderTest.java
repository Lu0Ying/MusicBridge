package com.musicbridge.provider.argos;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.common.RequestContext;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.translation.TranslationRequest;
import com.musicbridge.provider.translation.TranslationResult;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Argos 翻译 Provider：正常翻译、模型缺失、语言对不支持与行数校验（不启动真实侧车）。
 */
class ArgosTranslationProviderTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-24T00:00:00Z"), ZoneOffset.UTC);
    private static final RequestContext CTX = RequestContext.withBudget("user-1", 3, 1);

    @Test
    void translatesWithNormalizedLanguageCodes() {
        StubClient client = new StubClient(ArgosModelStatus.ok(), List.of("Hello", "World"));
        ArgosTranslationProvider provider = new ArgosTranslationProvider(client, CLOCK);

        TranslationResult result = provider.translate(new TranslationRequest(
                List.of("你好", "世界"), "zh-CN", "en-US", "v1"), CTX);

        assertTrue(result.hasMatch());
        assertEquals(List.of("Hello", "World"), result.lines());
        assertEquals("argos", result.providerId());
        assertEquals("argos", result.source().provider());
        assertEquals("zh", client.lastSource);
        assertEquals("en", client.lastTarget);
    }

    @Test
    void missingModelOrNotInstalledFailsWithClearProviderError() {
        ArgosTranslationProvider missing = new ArgosTranslationProvider(
                new StubClient(ArgosModelStatus.unavailable("MODEL_MISSING", "缺少 zh->en"), List.of()), CLOCK);
        ProviderException modelError = assertThrows(ProviderException.class,
                () -> missing.translate(new TranslationRequest(List.of("你好"), "zh-CN", "en", "v1"), CTX));
        assertEquals(ProviderErrorCode.UNSUPPORTED_INPUT, modelError.errorCode());
        assertEquals("MODEL_MISSING", modelError.providerErrorCode());

        ArgosTranslationProvider notInstalled = new ArgosTranslationProvider(
                new StubClient(ArgosModelStatus.unavailable("ARGOS_NOT_INSTALLED", "未安装"), List.of()), CLOCK);
        ProviderException installError = assertThrows(ProviderException.class,
                () -> notInstalled.translate(new TranslationRequest(List.of("你好"), "zh-CN", "en", "v1"), CTX));
        assertEquals("ARGOS_NOT_INSTALLED", installError.providerErrorCode());
    }

    @Test
    void rejectsUnknownOrSameLanguagePairAndMismatchedLineCount() {
        ArgosTranslationProvider provider = new ArgosTranslationProvider(
                new StubClient(ArgosModelStatus.ok(), List.of("only-one")), CLOCK);

        ProviderException unknown = assertThrows(ProviderException.class,
                () -> provider.translate(new TranslationRequest(List.of("hi"), "und", "en", "v1"), CTX));
        assertEquals("UNSUPPORTED_LANGUAGE_PAIR", unknown.providerErrorCode());

        ProviderException same = assertThrows(ProviderException.class,
                () -> provider.translate(new TranslationRequest(List.of("hi"), "en", "en", "v1"), CTX));
        assertEquals("UNSUPPORTED_LANGUAGE_PAIR", same.providerErrorCode());

        ProviderException mismatch = assertThrows(ProviderException.class,
                () -> provider.translate(new TranslationRequest(List.of("a", "b"), "zh-CN", "en", "v1"), CTX));
        assertEquals(ProviderErrorCode.TEMPORARY_UNAVAILABLE, mismatch.errorCode());
    }

    @Test
    void processClientWithoutPythonReportsUnavailableInsteadOfFakingTranslation() {
        ProcessArgosTranslateClient client = new ProcessArgosTranslateClient(new ObjectMapper(),
                "definitely-not-a-python-binary-m5");
        try {
            ArgosModelStatus status = client.status("zh", "en");
            assertFalse(status.available());
            assertEquals("ARGOS_NOT_INSTALLED", status.reason());
        } finally {
            client.close();
        }
    }

    private static final class StubClient implements ArgosTranslateClient {
        private final ArgosModelStatus status;
        private final List<String> translations;
        private String lastSource;
        private String lastTarget;

        private StubClient(ArgosModelStatus status, List<String> translations) {
            this.status = status;
            this.translations = translations;
        }

        @Override
        public ArgosModelStatus status(String sourceLanguage, String targetLanguage) {
            return status;
        }

        @Override
        public List<String> translate(List<String> lines, String sourceLanguage, String targetLanguage) {
            lastSource = sourceLanguage;
            lastTarget = targetLanguage;
            return translations;
        }
    }
}
