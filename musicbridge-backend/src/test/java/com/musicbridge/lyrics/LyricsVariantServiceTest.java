package com.musicbridge.lyrics;

import com.musicbridge.common.RequestContext;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.library.LibraryRecordingRow;
import com.musicbridge.library.LibraryRepository;
import com.musicbridge.provider.dto.SourceRef;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.lyrics.LyricLineDTO;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.translation.TranslationRequest;
import com.musicbridge.provider.translation.TranslationResult;
import com.musicbridge.provider.transliteration.TransliterationRequest;
import com.musicbridge.provider.transliteration.TransliterationResult;
import com.musicbridge.provider.transliteration.TransliterationScheme;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.settings.SettingsRepository;
import com.musicbridge.settings.UserSettingRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 歌词翻译/音译服务：逐行对齐、时间戳保持、缓存隔离、Provider 选择与失败映射、Mock 隔离。
 */
class LyricsVariantServiceTest {

    private static final String USER = "user-1";
    private static final String OTHER = "user-2";
    private static final String RECORDING_ID = "22222222-2222-4222-8222-222222222222";
    private static final Instant NOW = Instant.parse("2026-12-24T00:00:00Z");

    private LibraryRepository libraryRepository;
    private ProviderManager providerManager;
    private LyricsStore lyricsStore;
    private SettingsRepository settingsRepository;
    private ProviderProperties providerProperties;
    private LyricsVariantService service;

    @BeforeEach
    void setUp() {
        libraryRepository = mock(LibraryRepository.class);
        providerManager = mock(ProviderManager.class);
        lyricsStore = mock(LyricsStore.class);
        settingsRepository = mock(SettingsRepository.class);
        providerProperties = new ProviderProperties();
        enable("argos", true, null);
        enable("icu4j", true, null);
        enable("deepl", false, null);
        service = new LyricsVariantService(libraryRepository, providerManager, lyricsStore,
                settingsRepository, providerProperties);
        when(libraryRepository.findDetail(USER, RECORDING_ID)).thenReturn(Optional.of(row()));
        when(libraryRepository.findDetail(OTHER, RECORDING_ID)).thenReturn(Optional.empty());
        when(settingsRepository.findUserSetting(USER))
                .thenReturn(Optional.of(new UserSettingRecord(USER, "zh-CN", true, "argos", "en")));
        when(lyricsStore.find(RECORDING_ID)).thenReturn(Optional.of(syncedOriginal()));
        when(lyricsStore.findVariant(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.empty());
        when(lyricsStore.saveVariant(anyString(), anyString(), anyString(), anyString(), anyString(),
                any(), any())).thenReturn(Optional.empty());
    }

    @Test
    void translateSuccessPreservesTimestampsAndDoesNotOverwriteOriginal() {
        when(providerManager.translateFrom(eq("argos"), any(), any()))
                .thenReturn(translation("Hello", "World"));

        LyricsVariantView result = service.translate(USER, RECORDING_ID, null);

        assertTrue(result.available());
        assertEquals("TRANSLATION", result.kind());
        assertEquals("en", result.language());
        assertEquals("argos", result.provider());
        assertEquals("orig-1", result.sourceLyricsId());
        assertEquals("Hello\nWorld", result.plainText());
        assertTrue(result.synced());
        assertEquals(2, result.lines().size());
        assertEquals("Hello", result.lines().get(0).text());
        assertEquals(0, result.lines().get(0).startMs());
        assertEquals(1, result.lines().get(0).lineNo());
        assertEquals(3000, result.lines().get(1).startMs());
        assertEquals(2, result.lines().get(1).lineNo());
        assertFalse(result.cached());
        assertFalse(result.partial());
        verify(lyricsStore, never()).save(anyString(), anyString(), anyString(), any(), any());
        verify(lyricsStore).saveVariant(eq(RECORDING_ID), eq("orig-1"), eq("TRANSLATION"), eq("en"),
                eq("argos"), eq("Hello\nWorld"), eq(result.lines()));

        ArgumentCaptor<TranslationRequest> captor = ArgumentCaptor.forClass(TranslationRequest.class);
        verify(providerManager).translateFrom(eq("argos"), captor.capture(), any(RequestContext.class));
        assertEquals(List.of("你好", "世界"), captor.getValue().lines());
        assertEquals("zh-CN", captor.getValue().sourceLanguage());
        assertEquals("en", captor.getValue().targetLanguage());
        assertEquals("m5-v1", captor.getValue().modelVersion());
    }

    @Test
    void mapsArgosNotInstalledQuotaTimeoutNetworkAndPersistenceFailure() {
        doThrow(new ProviderException("argos", ProviderErrorCode.UNSUPPORTED_INPUT,
                "Argos 未安装", null, "ARGOS_NOT_INSTALLED", null, null, null))
                .when(providerManager).translateFrom(eq("argos"), any(), any());
        LyricsVariantView notInstalled = service.translate(USER, RECORDING_ID, null);
        assertEquals("ARGOS_NOT_INSTALLED", notInstalled.reason());
        assertEquals("ARGOS_NOT_INSTALLED", notInstalled.error().code());
        assertFalse(notInstalled.error().retryable());

        doThrow(new ProviderException("argos", ProviderErrorCode.QUOTA_EXCEEDED,
                "quota", null, "QUOTA_EXCEEDED", 429, null, null))
                .when(providerManager).translateFrom(eq("argos"), any(), any());
        assertEquals("QUOTA_EXCEEDED", service.translate(USER, RECORDING_ID, null).reason());

        doThrow(new ProviderException("argos", ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                "timeout", null, "TIMEOUT", null, null, null))
                .when(providerManager).translateFrom(eq("argos"), any(), any());
        LyricsVariantView timeout = service.translate(USER, RECORDING_ID, null);
        assertEquals("TRANSLATION_TIMEOUT", timeout.reason());
        assertTrue(timeout.error().retryable());

        doThrow(new ProviderException("argos", ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                "network", null, "NETWORK_ERROR", null, null, null))
                .when(providerManager).translateFrom(eq("argos"), any(), any());
        assertEquals("TRANSLATION_NETWORK_ERROR", service.translate(USER, RECORDING_ID, null).reason());

        when(providerManager.translateFrom(eq("argos"), any(), any()))
                .thenReturn(new TranslationResult(List.of("Hello", "World"), "zh-CN", "en",
                        "argos", new SourceRef("argos", null, "ARGOS_OFFLINE", NOW)));
        doThrow(new RuntimeException("db down")).when(lyricsStore).saveVariant(anyString(), anyString(),
                anyString(), anyString(), anyString(), anyString(), any());
        LyricsVariantView persistenceFailed = service.translate(USER, RECORDING_ID, null);
        assertTrue(persistenceFailed.available());
        assertFalse(persistenceFailed.persisted());
        assertEquals("VARIANT_PERSIST_FAILED", persistenceFailed.persistenceError().code());
        assertEquals("Hello", persistenceFailed.lines().get(0).text());
    }

    @Test
    void cachedTranslationSkipsProvider() {
        when(lyricsStore.findVariant(RECORDING_ID, "TRANSLATION", "en", "argos"))
                .thenReturn(Optional.of(new StoredLyrics("tr-1", RECORDING_ID, "orig-1", "en", "argos",
                        "Hello\nWorld", List.of(new LyricLineDTO(1, 0, null, "Hello"),
                        new LyricLineDTO(2, 3000, null, "World")), NOW)));

        LyricsVariantView result = service.translate(USER, RECORDING_ID, null);

        assertTrue(result.available());
        assertTrue(result.cached());
        assertEquals("Hello", result.lines().get(0).text());
        verify(providerManager, never()).translateFrom(anyString(), any(), any());
    }

    @Test
    void sameLanguageReturnsClearNoTranslationNeededWithoutProviderCall() {
        when(settingsRepository.findUserSetting(USER)).thenReturn(Optional.of(
                new UserSettingRecord(USER, "zh-CN", true, "argos", "zh-CN")));

        LyricsVariantView result = service.translate(USER, RECORDING_ID, null);

        assertFalse(result.available());
        assertEquals("SAME_LANGUAGE", result.reason());
        assertEquals("歌词已是目标语言，无需翻译", result.detail());
        verify(providerManager, never()).translateFrom(anyString(), any(), any());
    }

    @Test
    void traditionalOriginalWithSimplifiedTargetUsesLocalScriptConversionWithoutProviderCall() {
        when(settingsRepository.findUserSetting(USER)).thenReturn(Optional.of(
                new UserSettingRecord(USER, "zh-CN", true, "deepl", "zh-CN")));
        enable("deepl", true, "fake-key");
        when(lyricsStore.find(RECORDING_ID)).thenReturn(Optional.of(new StoredLyrics(
                "orig-1", RECORDING_ID, null, "zh-CN", "lrclib", null,
                List.of(new LyricLineDTO(1, 0, null, "唱歌 我閉著眼睛唱歌"),
                        new LyricLineDTO(2, 3000, null, "卻聽見有人唱和 怎麼會這樣呢")), NOW)));

        LyricsVariantView result = service.translate(USER, RECORDING_ID, null);

        assertTrue(result.available());
        assertEquals("zh-CN", result.language());
        assertEquals("local-script", result.provider());
        assertEquals("唱歌 我闭着眼睛唱歌\n却听见有人唱和 怎么会这样呢", result.plainText());
        verify(providerManager, never()).translateFrom(anyString(), any(), any());
        verify(lyricsStore).saveVariant(eq(RECORDING_ID), eq("orig-1"), eq("TRANSLATION"),
                eq("zh-CN"), eq("local-script"), eq("唱歌 我闭着眼睛唱歌\n却听见有人唱和 怎么会这样呢"), any());
    }

    @Test
    void targetLanguageChangeIsolatesCacheAndRequest() {
        when(lyricsStore.findVariant(RECORDING_ID, "TRANSLATION", "en", "argos"))
                .thenReturn(Optional.of(new StoredLyrics("tr-en", RECORDING_ID, "orig-1", "en", "argos",
                        "Hello", List.of(new LyricLineDTO(1, 0, null, "Hello")), NOW)));
        when(providerManager.translateFrom(eq("argos"), any(), any()))
                .thenReturn(new TranslationResult(List.of("こんにちは", "世界"), "zh-CN", "ja",
                        "argos", new SourceRef("argos", null, "ARGOS_OFFLINE", NOW)));

        LyricsVariantView result = service.translate(USER, RECORDING_ID, "ja");

        assertTrue(result.available());
        assertFalse(result.cached());
        assertEquals("ja", result.language());
        assertEquals("こんにちは", result.lines().get(0).text());
        verify(lyricsStore).findVariant(RECORDING_ID, "TRANSLATION", "ja", "argos");
        ArgumentCaptor<TranslationRequest> captor = ArgumentCaptor.forClass(TranslationRequest.class);
        verify(providerManager).translateFrom(eq("argos"), captor.capture(), any());
        assertEquals("ja", captor.getValue().targetLanguage());
    }

    @Test
    void providerChangeDoesNotReuseOldProviderOrSilentlyFallback() {
        when(settingsRepository.findUserSetting(USER)).thenReturn(Optional.of(
                new UserSettingRecord(USER, "zh-CN", true, "deepl", "en")));
        enable("deepl", true, "deepl-key");
        when(providerManager.translateFrom(eq("deepl"), any(), any()))
                .thenReturn(new TranslationResult(List.of("Hello", "World"), "zh-CN", "en",
                        "deepl", new SourceRef("deepl", null, "DEEPL_API", NOW)));

        LyricsVariantView result = service.translate(USER, RECORDING_ID, null);

        assertTrue(result.available());
        assertEquals("deepl", result.provider());
        verify(lyricsStore).findVariant(RECORDING_ID, "TRANSLATION", "en", "deepl");
        verify(providerManager).translateFrom(eq("deepl"), any(), any());
        verify(providerManager, never()).translateFrom(eq("argos"), any(), any());
        verify(lyricsStore).saveVariant(eq(RECORDING_ID), eq("orig-1"), eq("TRANSLATION"), eq("en"),
                eq("deepl"), anyString(), any());
    }

    @Test
    void deeplMissingKeyOrDisabledProviderReturnsClearReasonWithoutCall() {
        when(settingsRepository.findUserSetting(USER)).thenReturn(Optional.of(
                new UserSettingRecord(USER, "zh-CN", true, "deepl", "en")));
        enable("deepl", true, null);
        LyricsVariantView missingKey = service.translate(USER, RECORDING_ID, null);
        assertFalse(missingKey.available());
        assertEquals("API_KEY_MISSING", missingKey.reason());
        verify(providerManager, never()).translateFrom(anyString(), any(), any());

        enable("deepl", false, "key");
        LyricsVariantView disabled = service.translate(USER, RECORDING_ID, null);
        assertFalse(disabled.available());
        assertEquals("PROVIDER_DISABLED", disabled.reason());

        enable("argos", false, null);
        when(settingsRepository.findUserSetting(USER)).thenReturn(Optional.of(
                new UserSettingRecord(USER, "zh-CN", true, "argos", "en")));
        LyricsVariantView argosDisabled = service.translate(USER, RECORDING_ID, null);
        assertFalse(argosDisabled.available());
        assertEquals("PROVIDER_DISABLED", argosDisabled.reason());
    }

    @Test
    void mapsArgosModelMissingAndProviderFailures() {
        doThrow(new ProviderException("argos", ProviderErrorCode.UNSUPPORTED_INPUT,
                "缺少语言模型 zh->en", null, "MODEL_MISSING", null, null, null))
                .when(providerManager).translateFrom(eq("argos"), any(), any());
        LyricsVariantView missingModel = service.translate(USER, RECORDING_ID, null);
        assertEquals("MODEL_MISSING", missingModel.reason());
        verify(lyricsStore, never()).saveVariant(anyString(), anyString(), anyString(), anyString(),
                anyString(), any(), any());

        doThrow(ProviderException.temporary("argos", "网络不可达", null))
                .when(providerManager).translateFrom(eq("argos"), any(), any());
        assertEquals("PROVIDER_UNAVAILABLE", service.translate(USER, RECORDING_ID, null).reason());

        doThrow(ProviderException.rateLimited("argos", "限流", Duration.ofSeconds(5)))
                .when(providerManager).translateFrom(eq("argos"), any(), any());
        LyricsVariantView limited = service.translate(USER, RECORDING_ID, null);
        assertEquals("UPSTREAM_LIMITED", limited.reason());
        assertEquals(5, limited.retryAfterSeconds());
    }

    @Test
    void mapsDeepLAuthFailureAndUnsupportedPair() {
        when(settingsRepository.findUserSetting(USER)).thenReturn(Optional.of(
                new UserSettingRecord(USER, "zh-CN", true, "deepl", "en")));
        enable("deepl", true, "key");
        doThrow(new ProviderException("deepl", ProviderErrorCode.AUTH_INVALID, "鉴权失败",
                null, "AUTH_FAILED", 401, null, null))
                .when(providerManager).translateFrom(eq("deepl"), any(), any());
        assertEquals("AUTH_FAILED", service.translate(USER, RECORDING_ID, null).reason());

        doThrow(new ProviderException("deepl", ProviderErrorCode.UNSUPPORTED_INPUT, "不支持",
                null, "UNSUPPORTED_LANGUAGE_PAIR", 400, null, null))
                .when(providerManager).translateFrom(eq("deepl"), any(), any());
        assertEquals("UNSUPPORTED_LANGUAGE_PAIR", service.translate(USER, RECORDING_ID, null).reason());
    }

    @Test
    void partialLineFailureKeepsSucceededLinesAndOriginal() {
        when(providerManager.translateFrom(eq("argos"), any(), any()))
                .thenReturn(new TranslationResult(List.of("Hello", "  "), "zh-CN", "en",
                        "argos", new SourceRef("argos", null, "ARGOS_OFFLINE", NOW)));

        LyricsVariantView result = service.translate(USER, RECORDING_ID, null);

        assertTrue(result.available());
        assertTrue(result.partial());
        assertEquals(List.of(2), result.failedLineNos());
        assertEquals(1, result.lines().size());
        assertEquals("Hello", result.lines().get(0).text());
        assertEquals(0, result.lines().get(0).startMs());
        assertEquals("Hello", result.plainText());
        verify(lyricsStore).saveVariant(eq(RECORDING_ID), eq("orig-1"), eq("TRANSLATION"), eq("en"),
                eq("argos"), eq("Hello"), eq(result.lines()));
        verify(lyricsStore, never()).save(anyString(), anyString(), anyString(), any(), any());
    }

    @Test
    void allLinesFailedOrLineCountMismatchIsUnavailableAndNotSaved() {
        when(providerManager.translateFrom(eq("argos"), any(), any()))
                .thenReturn(new TranslationResult(List.of("", " "), "zh-CN", "en",
                        "argos", new SourceRef("argos", null, "ARGOS_OFFLINE", NOW)));
        LyricsVariantView failed = service.translate(USER, RECORDING_ID, null);
        assertFalse(failed.available());
        assertEquals("TRANSLATION_FAILED", failed.reason());

        doReturn(new TranslationResult(List.of("only"), "zh-CN", "en",
                "argos", new SourceRef("argos", null, "ARGOS_OFFLINE", NOW)))
                .when(providerManager).translateFrom(eq("argos"), any(), any());
        LyricsVariantView mismatch = service.translate(USER, RECORDING_ID, null);
        assertFalse(mismatch.available());
        assertEquals("PROVIDER_UNAVAILABLE", mismatch.reason());
        verify(lyricsStore, never()).saveVariant(anyString(), anyString(), anyString(), anyString(),
                anyString(), any(), any());
    }

    @Test
    void mockTranslationIsRejectedAndNotPersisted() {
        when(providerManager.translateFrom(eq("argos"), any(), any()))
                .thenReturn(new TranslationResult(List.of("Hello", "World"), "zh-CN", "en",
                        "mock-translation", new SourceRef("mock-translation", "1", "MOCK", NOW)));

        LyricsVariantView result = service.translate(USER, RECORDING_ID, null);

        assertFalse(result.available());
        assertEquals("MOCK_RESULT_NOT_USABLE", result.reason());
        verify(lyricsStore, never()).saveVariant(anyString(), anyString(), anyString(), anyString(),
                anyString(), any(), any());
    }

    @Test
    void plainLyricsGetLineNumbersWithoutTimestamps() {
        StoredLyrics plain = new StoredLyrics("orig-plain", RECORDING_ID, null, "zh-CN", "lrclib",
                "第一行\n\n第二行", List.of(), NOW);
        when(lyricsStore.find(RECORDING_ID)).thenReturn(Optional.of(plain));
        when(providerManager.translateFrom(eq("argos"), any(), any()))
                .thenReturn(new TranslationResult(List.of("Line1", "Line2"), "zh-CN", "en",
                        "argos", new SourceRef("argos", null, "ARGOS_OFFLINE", NOW)));

        LyricsVariantView result = service.translate(USER, RECORDING_ID, null);

        assertTrue(result.available());
        assertFalse(result.synced());
        assertEquals(2, result.lines().size());
        assertEquals(1, result.lines().get(0).lineNo());
        assertNull(result.lines().get(0).startMs());
        assertEquals("Line2", result.lines().get(1).text());
        assertEquals(2, result.lines().get(1).lineNo());
    }

    @Test
    void missingOriginalOrForeignRecordingIsHandled() {
        when(lyricsStore.find(RECORDING_ID)).thenReturn(Optional.empty());
        LyricsVariantView noLyrics = service.translate(USER, RECORDING_ID, null);
        assertFalse(noLyrics.available());
        assertEquals("LYRICS_NOT_AVAILABLE", noLyrics.reason());

        assertThrows(ResourceNotFoundException.class,
                () -> service.translate(OTHER, RECORDING_ID, null));
        assertThrows(ResourceNotFoundException.class,
                () -> service.transliterate(OTHER, RECORDING_ID));
    }

    @Test
    void chineseAndJapaneseTransliterationUseIcu4jAndPreserveTimestamps() {
        doReturn(new TransliterationResult(List.of("ni hao", "shi jie"), TransliterationScheme.PINYIN,
                "icu4j", new SourceRef("icu4j", null, "ICU4J_KUROMOJI", NOW)))
                .when(providerManager).transliterateFrom(eq("icu4j"), any(), any());

        LyricsVariantView chinese = service.transliterate(USER, RECORDING_ID);

        assertTrue(chinese.available());
        assertEquals("TRANSLITERATION", chinese.kind());
        assertEquals("PINYIN", chinese.scheme());
        assertEquals("icu4j", chinese.provider());
        assertEquals("zh-CN", chinese.language());
        assertEquals(0, chinese.lines().get(0).startMs());
        assertEquals(3000, chinese.lines().get(1).startMs());
        verify(lyricsStore).saveVariant(eq(RECORDING_ID), eq("orig-1"), eq("TRANSLITERATION"),
                eq("zh-CN"), eq("icu4j"), eq("ni hao\nshi jie"), eq(chinese.lines()));
        verify(lyricsStore, never()).save(anyString(), anyString(), anyString(), any(), any());

        StoredLyrics japanese = new StoredLyrics("orig-ja", RECORDING_ID, null, "ja-JP", "lrclib",
                null, List.of(new LyricLineDTO(1, 1000, null, "君の名は")), NOW);
        when(lyricsStore.find(RECORDING_ID)).thenReturn(Optional.of(japanese));
        doReturn(new TransliterationResult(List.of("kimi no na wa"), TransliterationScheme.ROMAJI,
                "icu4j", new SourceRef("icu4j", null, "ICU4J_KUROMOJI", NOW)))
                .when(providerManager).transliterateFrom(eq("icu4j"), any(), any());

        LyricsVariantView romaji = service.transliterate(USER, RECORDING_ID);
        assertTrue(romaji.available());
        assertEquals("ROMAJI", romaji.scheme());
        assertEquals("ja-JP", romaji.language());
        assertEquals(1000, romaji.lines().get(0).startMs());
        ArgumentCaptor<TransliterationRequest> captor = ArgumentCaptor.forClass(TransliterationRequest.class);
        verify(providerManager, org.mockito.Mockito.times(2))
                .transliterateFrom(eq("icu4j"), captor.capture(), any());
        assertEquals(TransliterationScheme.ROMAJI, captor.getAllValues().get(1).scheme());
    }

    @Test
    void unsupportedLanguageForTransliterationReturnsUnavailableWithoutProviderCall() {
        StoredLyrics english = new StoredLyrics("orig-en", RECORDING_ID, null, "en", "lrclib",
                "Hello world", List.of(), NOW);
        when(lyricsStore.find(RECORDING_ID)).thenReturn(Optional.of(english));

        LyricsVariantView result = service.transliterate(USER, RECORDING_ID);

        assertFalse(result.available());
        assertEquals("TRANSLITERATION_UNSUPPORTED", result.reason());
        verify(providerManager, never()).transliterateFrom(anyString(), any(), any());
        verify(lyricsStore, never()).saveVariant(anyString(), anyString(), anyString(), anyString(),
                anyString(), any(), any());
    }

    @Test
    void cachedTransliterationAndVariantsReadOnlyDoNotCallProvider() {
        StoredLyrics variant = new StoredLyrics("tr-1", RECORDING_ID, "orig-1", "zh-CN", "icu4j",
                "ni hao\nshi jie", List.of(new LyricLineDTO(1, 0, null, "ni hao"),
                new LyricLineDTO(2, 3000, null, "shi jie")), NOW);
        when(lyricsStore.findVariant(RECORDING_ID, "TRANSLATION", "en", "argos"))
                .thenReturn(Optional.of(new StoredLyrics("tr-0", RECORDING_ID, "orig-1", "en", "argos",
                        "Hello\nWorld", List.of(new LyricLineDTO(1, 0, null, "Hello"),
                        new LyricLineDTO(2, 3000, null, "World")), NOW)));
        when(lyricsStore.findVariant(RECORDING_ID, "TRANSLITERATION", "zh-CN", "icu4j"))
                .thenReturn(Optional.of(variant));

        LyricsVariantsResult variants = service.variants(USER, RECORDING_ID, null);
        assertTrue(variants.translation() != null && variants.translation().cached());
        assertTrue(variants.transliteration() != null && variants.transliteration().cached());
        assertEquals("PINYIN", variants.transliteration().scheme());
        assertTrue(service.transliterate(USER, RECORDING_ID).cached());
        verify(providerManager, never()).translateFrom(anyString(), any(), any());
        verify(providerManager, never()).transliterateFrom(anyString(), any(), any());
    }

    @Test
    void mockTransliterationIsRejectedAndNotPersisted() {
        when(providerManager.transliterateFrom(eq("icu4j"), any(), any()))
                .thenReturn(new TransliterationResult(List.of("ni hao", "shi jie"),
                        TransliterationScheme.PINYIN, "mock-transliteration",
                        new SourceRef("mock-transliteration", "1", "MOCK", NOW)));

        LyricsVariantView result = service.transliterate(USER, RECORDING_ID);

        assertFalse(result.available());
        assertEquals("MOCK_RESULT_NOT_USABLE", result.reason());
        verify(lyricsStore, never()).saveVariant(anyString(), anyString(), anyString(), anyString(),
                anyString(), any(), any());
        verify(lyricsStore, never()).save(anyString(), anyString(), anyString(), any(), any());
    }

    private void enable(String providerId, boolean enabled, String apiKey) {
        ProviderProperties.ProviderSetting setting = providerProperties.getEntries()
                .computeIfAbsent(providerId, key -> new ProviderProperties.ProviderSetting());
        setting.setEnabled(enabled);
        setting.setApiKey(apiKey == null ? "" : apiKey);
    }

    private TranslationResult translation(String... lines) {
        return new TranslationResult(List.of(lines), "zh-CN", "en", "argos",
                new SourceRef("argos", null, "ARGOS_OFFLINE", NOW));
    }

    private StoredLyrics syncedOriginal() {
        return new StoredLyrics("orig-1", RECORDING_ID, null, "zh-CN", "lrclib", null,
                List.of(new LyricLineDTO(1, 0, null, "你好"),
                        new LyricLineDTO(2, 3000, null, "世界")), NOW);
    }

    private LibraryRecordingRow row() {
        return new LibraryRecordingRow(NOW, false, "RECOGNITION", RECORDING_ID, "晴天",
                List.of("周杰伦"), 269_000, "ORIGINAL", "work-1", "晴天", null, true,
                null, null, null, null, null, null, null, null, null, null, null, false);
    }
}
