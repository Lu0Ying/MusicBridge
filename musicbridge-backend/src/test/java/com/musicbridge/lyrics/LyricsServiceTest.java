package com.musicbridge.lyrics;

import com.musicbridge.common.RequestContext;
import com.musicbridge.library.LibraryRecordingRow;
import com.musicbridge.library.LibraryRepository;
import com.musicbridge.provider.dto.SourceRef;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.lyrics.LyricLineDTO;
import com.musicbridge.provider.lyrics.LyricsDTO;
import com.musicbridge.provider.lyrics.LyricsKind;
import com.musicbridge.provider.lyrics.LyricsQuery;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.settings.SettingsRepository;
import com.musicbridge.settings.UserSettingRecord;
import com.musicbridge.web.InvalidRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
 * 歌词服务：曲库归属、持久化命中、Provider 匹配/失败映射、Mock 隔离与参数/设置合并。
 */
class LyricsServiceTest {

    private static final String USER = "user-1";
    private static final String RECORDING_ID = "22222222-2222-4222-8222-222222222222";
    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");

    private LibraryRepository libraryRepository;
    private ProviderManager providerManager;
    private LyricsStore lyricsStore;
    private SettingsRepository settingsRepository;
    private LyricsService service;

    @BeforeEach
    void setUp() {
        libraryRepository = mock(LibraryRepository.class);
        providerManager = mock(ProviderManager.class);
        lyricsStore = mock(LyricsStore.class);
        settingsRepository = mock(SettingsRepository.class);
        service = new LyricsService(libraryRepository, providerManager, lyricsStore, settingsRepository);
        when(libraryRepository.findDetail(USER, RECORDING_ID)).thenReturn(Optional.of(row()));
        when(libraryRepository.findExternalIds(List.of(RECORDING_ID)))
                .thenReturn(Map.of(RECORDING_ID, Map.of("MBID", "mb-1")));
        when(settingsRepository.findUserSetting(USER)).thenReturn(Optional.empty());
        when(lyricsStore.find(RECORDING_ID)).thenReturn(Optional.empty());
        when(lyricsStore.save(anyString(), anyString(), anyString(), any(), any()))
                .thenReturn(Optional.empty());
    }

    @Test
    void storedLyricsHitSkipsProviderAndNormalizesLines() {
        when(lyricsStore.find(RECORDING_ID)).thenReturn(Optional.of(new StoredLyrics(
                "lyrics-1", RECORDING_ID, "zh-CN", "lrclib", "plain",
                List.of(new LyricLineDTO(2, 3000, null, "第二行"),
                        new LyricLineDTO(1, 1000, null, "第一行")), NOW)));

        LyricsAvailability result = service.get(USER, RECORDING_ID, null, null);

        assertTrue(result.available());
        assertEquals("lyrics-1", result.lyricsId());
        assertEquals("lrclib", result.source());
        assertEquals(2, result.lines().size());
        assertEquals("第一行", result.lines().get(0).text());
        assertEquals(1, result.lines().get(0).lineNo());
        verify(providerManager, never()).fetchLyrics(any(), any());
    }

    @Test
    void fetchSuccessNormalizesLinesAndPersists() {
        when(providerManager.fetchLyrics(any(), any())).thenReturn(new LyricsDTO(
                "lrclib-1", null, LyricsKind.ORIGINAL, "zh-CN", "普通歌词",
                List.of(new LyricLineDTO(0, 3000, null, "第二行"),
                        new LyricLineDTO(0, 1000, null, "第一行"),
                        new LyricLineDTO(0, 2000, null, "  ")),
                new SourceRef("lrclib", "1", "LRCLIB", NOW)));

        LyricsAvailability result = service.get(USER, RECORDING_ID, null, null);

        assertTrue(result.available());
        assertTrue(result.synced());
        assertEquals("普通歌词", result.plainText());
        assertEquals("lrclib", result.source());
        assertEquals("1", result.sourceRecordId());
        assertEquals(2, result.lines().size());
        assertEquals("第一行", result.lines().get(0).text());
        assertEquals(1, result.lines().get(0).lineNo());
        assertEquals("第二行", result.lines().get(1).text());
        verify(lyricsStore).save(eq(RECORDING_ID), eq("zh-CN"), eq("lrclib"), eq("普通歌词"),
                eq(result.lines()));
    }

    @Test
    void plainOnlyLyricsReturnsNonSyncedView() {
        when(providerManager.fetchLyrics(any(), any())).thenReturn(new LyricsDTO(
                "lrclib-2", null, LyricsKind.ORIGINAL, "zh-CN", "只有普通歌词", List.of(),
                new SourceRef("lrclib", "2", "LRCLIB", NOW)));

        LyricsAvailability result = service.get(USER, RECORDING_ID, null, null);

        assertTrue(result.available());
        assertFalse(result.synced());
        assertEquals("只有普通歌词", result.plainText());
        assertTrue(result.lines().isEmpty());
    }

    @Test
    void buildsQueryFromLibraryMetadataAndUserSettings() {
        when(settingsRepository.findUserSetting(USER))
                .thenReturn(Optional.of(new UserSettingRecord(USER, "zh-TW", false)));
        when(providerManager.fetchLyrics(any(), any())).thenThrow(ProviderException.noMatch("lrclib", "empty"));

        service.get(USER, RECORDING_ID, null, null);

        ArgumentCaptor<LyricsQuery> captor = ArgumentCaptor.forClass(LyricsQuery.class);
        verify(providerManager).fetchLyrics(captor.capture(), any(RequestContext.class));
        LyricsQuery query = captor.getValue();
        assertEquals("mb-1", query.recordingMbid());
        assertEquals("晴天", query.title());
        assertEquals("周杰伦, 费玉清", query.artist());
        assertEquals("叶惠美", query.album());
        assertEquals(Duration.ofMillis(269_000), query.duration());
        assertEquals("zh-TW", query.language());
        assertFalse(query.preferSynced());
    }

    @Test
    void explicitParamsOverrideSettings() {
        when(settingsRepository.findUserSetting(USER))
                .thenReturn(Optional.of(new UserSettingRecord(USER, "zh-TW", false)));
        when(providerManager.fetchLyrics(any(), any())).thenThrow(ProviderException.noMatch("lrclib", "empty"));

        service.get(USER, RECORDING_ID, "en", true);

        ArgumentCaptor<LyricsQuery> captor = ArgumentCaptor.forClass(LyricsQuery.class);
        verify(providerManager).fetchLyrics(captor.capture(), any(RequestContext.class));
        assertEquals("en", captor.getValue().language());
        assertTrue(captor.getValue().preferSynced());
    }

    @Test
    void noMatchAndEmptyResultsBecomeNoLyrics() {
        doThrow(ProviderException.noMatch("lrclib", "empty"))
                .when(providerManager).fetchLyrics(any(), any());

        LyricsAvailability result = service.get(USER, RECORDING_ID, null, null);

        assertFalse(result.available());
        assertEquals("NO_LYRICS", result.reason());
        verify(lyricsStore, never()).save(anyString(), anyString(), anyString(), any(), any());

        doReturn(new LyricsDTO(
                "empty", null, LyricsKind.ORIGINAL, "zh-CN", null, List.of(), null))
                .when(providerManager).fetchLyrics(any(), any());
        LyricsAvailability empty = service.get(USER, RECORDING_ID, null, null);
        assertFalse(empty.available());
        assertEquals("NO_LYRICS", empty.reason());
    }

    @Test
    void mapsProviderFailuresToUnavailableReasons() {
        doThrow(ProviderException.temporary("lrclib", "网络不可达", null))
                .when(providerManager).fetchLyrics(any(), any());
        LyricsAvailability unavailable = service.get(USER, RECORDING_ID, null, null);
        assertFalse(unavailable.available());
        assertEquals("PROVIDER_UNAVAILABLE", unavailable.reason());

        doThrow(ProviderException.rateLimited("lrclib", "限流", Duration.ofSeconds(7)))
                .when(providerManager).fetchLyrics(any(), any());
        LyricsAvailability limited = service.get(USER, RECORDING_ID, null, null);
        assertFalse(limited.available());
        assertEquals("UPSTREAM_LIMITED", limited.reason());
        assertEquals(7, limited.retryAfterSeconds());
    }

    @Test
    void mockProviderIsRejectedAndNeverPersisted() {
        when(providerManager.fetchLyrics(any(), any())).thenReturn(new LyricsDTO(
                "mock-id", null, LyricsKind.ORIGINAL, "zh-CN", "示例歌词", List.of(),
                new SourceRef("mock-lyrics", "mock", "MOCK", NOW)));

        LyricsAvailability result = service.get(USER, RECORDING_ID, null, null);

        assertFalse(result.available());
        assertEquals("MOCK_RESULT_NOT_USABLE", result.reason());
        verify(lyricsStore, never()).save(anyString(), anyString(), anyString(), any(), any());
    }

    @Test
    void storeFailureDoesNotBreakResponse() {
        when(providerManager.fetchLyrics(any(), any())).thenReturn(new LyricsDTO(
                "lrclib-3", null, LyricsKind.ORIGINAL, "zh-CN", "歌词", List.of(),
                new SourceRef("lrclib", "3", "LRCLIB", NOW)));
        doThrow(new RuntimeException("db down")).when(lyricsStore)
                .save(anyString(), anyString(), anyString(), any(), any());

        LyricsAvailability result = service.get(USER, RECORDING_ID, null, null);

        assertTrue(result.available());
        assertEquals("歌词", result.plainText());
        assertFalse(result.persisted(), "持久化失败必须与获取成功区分");
        assertEquals("LYRICS_PERSIST_FAILED", result.persistenceError().code());
        assertTrue(result.persistenceError().retryable());
    }

    @Test
    void mapsTimeoutNetworkFormatAndQuotaLyricsErrors() {
        doThrow(new ProviderException("lrclib", com.musicbridge.provider.error.ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                "timeout", null, "TIMEOUT", null, null, null))
                .when(providerManager).fetchLyrics(any(), any());
        LyricsAvailability timeout = service.get(USER, RECORDING_ID, null, null);
        assertEquals("LYRICS_TIMEOUT", timeout.reason());
        assertTrue(timeout.error().retryable());

        doThrow(new ProviderException("lrclib", com.musicbridge.provider.error.ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                "network", null, "NETWORK_ERROR", null, null, null))
                .when(providerManager).fetchLyrics(any(), any());
        LyricsAvailability network = service.get(USER, RECORDING_ID, null, null);
        assertEquals("LYRICS_NETWORK_ERROR", network.reason());
        assertTrue(network.error().retryable());

        doThrow(new ProviderException("lrclib", com.musicbridge.provider.error.ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                "bad json", null, "INVALID_RESPONSE", null, null, null))
                .when(providerManager).fetchLyrics(any(), any());
        LyricsAvailability format = service.get(USER, RECORDING_ID, null, null);
        assertEquals("LYRICS_FORMAT_ERROR", format.reason());
        assertFalse(format.error().retryable());

        doThrow(new ProviderException("lrclib", com.musicbridge.provider.error.ProviderErrorCode.QUOTA_EXCEEDED,
                "quota", null, "QUOTA_EXCEEDED", 429, null, null))
                .when(providerManager).fetchLyrics(any(), any());
        LyricsAvailability quota = service.get(USER, RECORDING_ID, null, null);
        assertEquals("QUOTA_EXCEEDED", quota.reason());
        assertFalse(quota.error().retryable());
    }

    @Test
    void missingLibraryEntryOrMalformedIdIsRejected() {
        when(libraryRepository.findDetail(USER, RECORDING_ID)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> service.get(USER, RECORDING_ID, null, null));
        assertThrows(InvalidRequestException.class, () -> service.get(USER, "bad", null, null));
    }

    @Test
    void blankProviderDataReturnsNoLyrics() {
        when(providerManager.fetchLyrics(any(), any())).thenReturn(new LyricsDTO(
                "lrclib-4", null, LyricsKind.ORIGINAL, "zh-CN", "  ", List.of(),
                new SourceRef("lrclib", "4", "LRCLIB", NOW)));

        LyricsAvailability result = service.get(USER, RECORDING_ID, null, null);
        assertFalse(result.available());
        assertEquals("NO_LYRICS", result.reason());
        assertNull(result.plainText());
    }

    private LibraryRecordingRow row() {
        return new LibraryRecordingRow(NOW, false, "RECOGNITION", RECORDING_ID, "晴天",
                List.of("周杰伦", "费玉清"), 269_000, "ORIGINAL", "work-1", "晴天", null, true,
                null, null, null, null, null, "release-1", "叶惠美", null, null, null, null, true);
    }
}
