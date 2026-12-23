package com.musicbridge.lyricsdraft;

import com.musicbridge.common.RequestContext;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.library.LibraryRepository;
import com.musicbridge.provider.MusicProvider;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.lyricsdraft.LyricsDraftProvider;
import com.musicbridge.provider.lyricsdraft.LyricsDraftRequest;
import com.musicbridge.provider.lyricsdraft.LyricsDraftResult;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.registry.ProviderRegistry;
import com.musicbridge.settings.SettingsRepository;
import com.musicbridge.settings.UserSettingRecord;
import com.musicbridge.web.InvalidRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * M7 歌词草稿服务：默认关闭、Provider 配置/错误映射、原创约束、独立保存与用户隔离。
 */
class LyricsDraftServiceTest {

    private static final String USER = "user-1";
    private static final String OTHER = "user-2";
    private static final String RECORDING_ID = "22222222-2222-4222-8222-222222222222";
    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");

    private InMemoryLyricsDraftRepository repository;
    private SettingsRepository settingsRepository;
    private LibraryRepository libraryRepository;
    private ProviderManager providerManager;
    private ProviderRegistry providerRegistry;
    private ProviderProperties providerProperties;
    private LyricsDraftProvider provider;
    private LyricsDraftService service;

    @BeforeEach
    void setUp() {
        repository = new InMemoryLyricsDraftRepository();
        settingsRepository = mock(SettingsRepository.class);
        libraryRepository = mock(LibraryRepository.class);
        providerManager = mock(ProviderManager.class);
        providerRegistry = mock(ProviderRegistry.class);
        providerProperties = new ProviderProperties();
        provider = new StubProvider(providerProperties);
        when(settingsRepository.findUserSetting(USER))
                .thenReturn(Optional.of(new UserSettingRecord(USER, "zh-CN", true, "argos", "zh-CN", true)));
        when(settingsRepository.findUserSetting(OTHER))
                .thenReturn(Optional.of(new UserSettingRecord(OTHER, "zh-CN", true, "argos", "zh-CN", false)));
        when(providerRegistry.find("openai-compatible")).thenReturn(Optional.of(provider));
        when(libraryRepository.findDetail(USER, RECORDING_ID))
                .thenReturn(Optional.of(mock(com.musicbridge.library.LibraryRecordingRow.class)));
        when(providerRegistry.find("openai-compatible")).thenReturn(Optional.of(provider));
        configureProvider(true, "model-1", "secret-key");
        provider = new com.musicbridge.provider.openai.OpenAiCompatibleLyricsProvider(
                providerProperties, new com.fasterxml.jackson.databind.ObjectMapper(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(providerRegistry.find("openai-compatible")).thenReturn(Optional.of(provider));
        service = newService();
    }

    private LyricsDraftService newService() {
        return new LyricsDraftService(repository, settingsRepository, libraryRepository,
                providerManager, providerRegistry, providerProperties,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private void configureProvider(boolean enabled, String model, String key) {
        ProviderProperties.ProviderSetting setting =
                providerProperties.getEntries().computeIfAbsent("openai-compatible",
                        id -> new ProviderProperties.ProviderSetting());
        setting.setEnabled(enabled);
        setting.setBaseUrl("https://llm.test/v1");
        setting.setModel(model);
        setting.setApiKey(key);
    }

    @Test
    void featureDisabledByDefaultRejectsBeforeAnyProviderCall() {
        when(settingsRepository.findUserSetting(USER)).thenReturn(Optional.of(
                new UserSettingRecord(USER, "zh-CN", true, "argos", "zh-CN", false)));

        LyricsDraftApiException error = assertThrows(LyricsDraftApiException.class,
                () -> service.generate(USER, request()));

        assertEquals("AI_FEATURE_DISABLED", error.code());
        assertEquals(403, error.status().value());
        verify(providerManager, never()).generateLyricsDraftFrom(anyString(), any(), any());
        assertEquals(0, repository.count(USER, null));
    }

    @Test
    void missingProviderConfigOrDisabledProviderReturnsExplicitError() {
        configureProvider(false, "model-1", "secret-key");
        assertEquals("AI_PROVIDER_NOT_CONFIGURED",
                assertThrows(LyricsDraftApiException.class, () -> service.generate(USER, request())).code());

        configureProvider(true, "", "");
        LyricsDraftApiException missing = assertThrows(LyricsDraftApiException.class,
                () -> service.generate(USER, request()));
        assertEquals("AI_PROVIDER_NOT_CONFIGURED", missing.code());
        assertTrue(missing.details().containsKey("missingConfigItems"));
        verify(providerManager, never()).generateLyricsDraftFrom(anyString(), any(), any());
    }

    @Test
    void generatesIndependentDraftWithoutTouchingOriginalLyricsAndNeverLeaksKey() {
        when(providerManager.generateLyricsDraftFrom(eq("openai-compatible"), any(), any()))
                .thenReturn(new LyricsDraftResult("新的原创歌词\n第二行", "openai-compatible",
                        "model-1", NOW));

        LyricsDraftView view = service.generate(USER, request());

        assertNotNull(view.draftId());
        assertEquals("AI_DRAFT", view.type());
        assertEquals("DRAFT", view.status());
        assertTrue(view.content().contains("新的原创歌词"));
        assertEquals("zh-CN", view.targetLanguage());
        assertEquals("model-1", view.model());
        assertEquals(RECORDING_ID, view.recordingId());
        assertFalse(view.toString().contains("secret-key"));
        assertEquals(1, repository.count(USER, null));
        assertEquals(0, repository.count(OTHER, null));
        verify(providerManager).generateLyricsDraftFrom(eq("openai-compatible"),
                any(LyricsDraftRequest.class), any(RequestContext.class));
    }

    @Test
    void supportsDraftWithoutRecordingAssociation() {
        when(providerManager.generateLyricsDraftFrom(anyString(), any(), any()))
                .thenReturn(new LyricsDraftResult("原创草稿", "openai-compatible", "model-1", NOW));

        LyricsDraftView view = service.generate(USER, new LyricsDraftService.GenerateRequest(
                null, "海边清晨", "en", "轻快", "民谣", "主歌副歌"));

        assertEquals(null, view.recordingId());
        assertEquals("海边清晨", view.theme());
        assertTrue(view.content().contains("原创草稿"));
    }

    @Test
    void rejectsProhibitedReproductionOrImitationRequests() {
        String[] prompts = {
                "帮我生成周杰伦《晴天》的原版歌词",
                "续写林俊杰的歌词",
                "仿写一首周杰伦的歌词",
                "生成《稻香》歌词"
        };
        for (String theme : prompts) {
            LyricsDraftApiException error = assertThrows(LyricsDraftApiException.class,
                    () -> service.generate(USER, new LyricsDraftService.GenerateRequest(
                            RECORDING_ID, theme, "zh-CN", null, null, null)));
            assertEquals("AI_INPUT_INVALID", error.code());
            assertEquals(400, error.status().value());
        }
        verify(providerManager, never()).generateLyricsDraftFrom(anyString(), any(), any());
        assertEquals(0, repository.count(USER, null));
    }

    @Test
    void providerFailuresMapToDistinctRetryableErrorsAndNeverCreateDraft() {
        assertMapped(new ProviderException("openai-compatible", ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                "timeout", null, "TIMEOUT", null, null, null), "AI_TIMEOUT", 504);
        assertMapped(new ProviderException("openai-compatible", ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                "network", null, "NETWORK_ERROR", null, null, null), "AI_NETWORK_ERROR", 502);
        assertMapped(new ProviderException("openai-compatible", ProviderErrorCode.AUTH_INVALID,
                "auth", null, "AUTH_INVALID", 401, null, null), "AI_API_KEY_INVALID", 502);
        assertMapped(new ProviderException("openai-compatible", ProviderErrorCode.QUOTA_EXCEEDED,
                "quota", null, "QUOTA_EXCEEDED", 429, null, null), "AI_QUOTA_EXCEEDED", 429);
        assertMapped(ProviderException.rateLimited("openai-compatible", "rate", java.time.Duration.ofSeconds(4)),
                "AI_RATE_LIMITED", 429);
        assertMapped(new ProviderException("openai-compatible", ProviderErrorCode.UNSUPPORTED_INPUT,
                "input", null, "INPUT_INVALID", 400, null, null), "AI_INPUT_INVALID", 400);
        assertMapped(ProviderException.temporary("openai-compatible", "down", null),
                "AI_PROVIDER_UNAVAILABLE", 502);
        assertEquals(0, repository.count(USER, null), "生成失败不得留下伪成功草稿");
    }

    private void assertMapped(ProviderException exception, String expectedCode, int expectedStatus) {
        org.mockito.Mockito.doThrow(exception).when(providerManager)
                .generateLyricsDraftFrom(anyString(), any(), any());
        LyricsDraftApiException error = assertThrows(LyricsDraftApiException.class,
                () -> service.generate(USER, request()));
        assertEquals(expectedCode, error.code());
        assertEquals(expectedStatus, error.status().value());
    }

    @Test
    void emptyOrMalformedOutputIsRejectedWithoutSaving() {
        when(providerManager.generateLyricsDraftFrom(anyString(), any(), any()))
                .thenReturn(new LyricsDraftResult("   ", "openai-compatible", "model-1", NOW));
        assertEquals("AI_OUTPUT_EMPTY",
                assertThrows(LyricsDraftApiException.class, () -> service.generate(USER, request())).code());

        when(providerManager.generateLyricsDraftFrom(anyString(), any(), any()))
                .thenReturn(new LyricsDraftResult("a".repeat(50001), "openai-compatible", "model-1", NOW));
        assertEquals("AI_OUTPUT_FORMAT_INVALID",
                assertThrows(LyricsDraftApiException.class, () -> service.generate(USER, request())).code());

        when(providerManager.generateLyricsDraftFrom(anyString(), any(), any()))
                .thenReturn(new LyricsDraftResult("无法协助生成已有歌曲歌词", "openai-compatible", "model-1", NOW));
        assertEquals("AI_INPUT_INVALID",
                assertThrows(LyricsDraftApiException.class, () -> service.generate(USER, request())).code());
        assertEquals(0, repository.count(USER, null));
    }

    @Test
    void mockProviderResultIsRejected() {
        when(providerManager.generateLyricsDraftFrom(anyString(), any(), any()))
                .thenReturn(new LyricsDraftResult("示例", "mock-draft", "mock", NOW));
        LyricsDraftApiException error = assertThrows(LyricsDraftApiException.class,
                () -> service.generate(USER, request()));
        assertEquals("MOCK_RESULT_NOT_USABLE", error.code());
        assertEquals(0, repository.count(USER, null));
    }

    @Test
    void saveFailureReturnsExplicitErrorAndLeavesNoDraft() {
        LyricsDraftRepository failing = mock(LyricsDraftRepository.class);
        org.mockito.Mockito.doThrow(new RuntimeException("db down")).when(failing).insert(any());
        when(providerManager.generateLyricsDraftFrom(anyString(), any(), any()))
                .thenReturn(new LyricsDraftResult("原创草稿", "openai-compatible", "model-1", NOW));
        LyricsDraftService failingService = new LyricsDraftService(failing, settingsRepository,
                libraryRepository, providerManager, providerRegistry, providerProperties,
                Clock.fixed(NOW, ZoneOffset.UTC));
        LyricsDraftApiException error = assertThrows(LyricsDraftApiException.class,
                () -> failingService.generate(USER, request()));
        assertEquals("AI_DRAFT_SAVE_FAILED", error.code());
        assertEquals(500, error.status().value());
    }

    @Test
    void draftLifecycleIsUserIsolatedAndEditingMarksEdited() {
        when(providerManager.generateLyricsDraftFrom(anyString(), any(), any()))
                .thenReturn(new LyricsDraftResult("初始草稿", "openai-compatible", "model-1", NOW));
        LyricsDraftView created = service.generate(USER, request());

        LyricsDraftPage page = service.list(USER, 0, 20, RECORDING_ID);
        assertEquals(1, page.items().size());
        assertEquals(0, service.list(OTHER, 0, 20, null).items().size());
        assertThrows(LyricsDraftApiException.class, () -> service.get(OTHER, created.draftId()));

        LyricsDraftView updated = service.update(USER, created.draftId(), "  修改后的草稿\n第二行  ");
        assertEquals("EDITED", updated.status());
        assertEquals("修改后的草稿\n第二行", updated.content());
        assertThrows(LyricsDraftApiException.class,
                () -> service.update(OTHER, created.draftId(), "越权修改"));
        assertThrows(LyricsDraftApiException.class,
                () -> service.delete(OTHER, created.draftId()));
        assertThrows(LyricsDraftApiException.class,
                () -> service.update(USER, created.draftId(), "   "));

        service.delete(USER, created.draftId());
        assertEquals(0, service.list(USER, 0, 20, null).items().size());
        assertThrows(LyricsDraftApiException.class, () -> service.get(USER, created.draftId()));
    }

    @Test
    void malformedDraftIdAndPaginationUseValidationErrors() {
        assertThrows(InvalidRequestException.class, () -> service.get(USER, "bad"));
        assertThrows(InvalidRequestException.class, () -> service.delete(USER, "bad"));
        assertThrows(InvalidRequestException.class, () -> service.list(USER, -1, 20, null));
        assertThrows(InvalidRequestException.class, () -> service.list(USER, 0, 51, null));
        assertThrows(InvalidRequestException.class, () -> service.list(USER, 0, 20, "bad"));
    }

    private static LyricsDraftService.GenerateRequest request() {
        return new LyricsDraftService.GenerateRequest(RECORDING_ID, "雨夜归途", "zh-CN",
                "安静", "民谣", "主歌/副歌");
    }

    private static final class StubProvider implements LyricsDraftProvider {
        private final ProviderProperties properties;

        private StubProvider(ProviderProperties properties) {
            this.properties = properties;
        }

        @Override
        public String id() {
            return "openai-compatible";
        }

        @Override
        public ProviderCapability capability() {
            return ProviderCapability.LYRICS_GENERATION;
        }

        @Override
        public com.musicbridge.provider.health.ProviderConfigStatus checkConfig() {
            return new com.musicbridge.provider.openai.OpenAiCompatibleLyricsProvider(
                    properties, new com.fasterxml.jackson.databind.ObjectMapper(),
                    Clock.fixed(NOW, ZoneOffset.UTC)).checkConfig();
        }

        @Override
        public com.musicbridge.provider.health.ProviderHealth probeHealth() {
            return com.musicbridge.provider.health.ProviderHealth.ok("test");
        }

        @Override
        public LyricsDraftResult generate(LyricsDraftRequest request, RequestContext ctx) {
            return new LyricsDraftResult("stub", "openai-compatible", "model-1", NOW);
        }
    }

    private static final class InMemoryLyricsDraftRepository implements LyricsDraftRepository {
        private final Map<String, LyricsDraftRecord> drafts = new LinkedHashMap<>();

        @Override
        public void insert(LyricsDraftRecord draft) {
            drafts.put(draft.id(), draft);
        }

        @Override
        public Optional<LyricsDraftRecord> findByIdAndUserId(String draftId, String userId) {
            LyricsDraftRecord draft = drafts.get(draftId);
            return draft != null && draft.userId().equals(userId) ? Optional.of(draft) : Optional.empty();
        }

        @Override
        public List<LyricsDraftRecord> findPage(String userId, String recordingId, int offset, int limit) {
            return drafts.values().stream()
                    .filter(draft -> draft.userId().equals(userId))
                    .filter(draft -> recordingId == null || recordingId.equals(draft.recordingId()))
                    .sorted((a, b) -> b.createdAt().compareTo(a.createdAt()))
                    .skip(offset).limit(limit).toList();
        }

        @Override
        public long count(String userId, String recordingId) {
            return drafts.values().stream()
                    .filter(draft -> draft.userId().equals(userId))
                    .filter(draft -> recordingId == null || recordingId.equals(draft.recordingId()))
                    .count();
        }

        @Override
        public boolean updateContent(String draftId, String userId, String content, Instant updatedAt) {
            LyricsDraftRecord existing = drafts.get(draftId);
            if (existing == null || !existing.userId().equals(userId)) {
                return false;
            }
            drafts.put(draftId, new LyricsDraftRecord(existing.id(), existing.userId(),
                    existing.recordingId(), existing.draftType(), "EDITED", content,
                    existing.targetLanguage(), existing.providerId(), existing.model(),
                    existing.theme(), existing.mood(), existing.style(), existing.structure(),
                    existing.createdAt(), updatedAt));
            return true;
        }

        @Override
        public boolean deleteByIdAndUserId(String draftId, String userId) {
            LyricsDraftRecord existing = drafts.get(draftId);
            if (existing == null || !existing.userId().equals(userId)) {
                return false;
            }
            drafts.remove(draftId);
            return true;
        }
    }
}
