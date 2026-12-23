package com.musicbridge.download;

import com.musicbridge.common.RequestContext;
import com.musicbridge.config.DownloadProperties;
import com.musicbridge.library.LibraryRecordingRow;
import com.musicbridge.library.LibraryRepository;
import com.musicbridge.preview.PreviewCompliance;
import com.musicbridge.provider.download.DownloadQuery;
import com.musicbridge.provider.download.DownloadSourceDescriptor;
import com.musicbridge.provider.dto.MetadataRecord;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.security.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 来源能力分类：试听/商店页/完整下载/本地文件互不混淆，且只签发可用来源引用。
 */
class RecordingSourceServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String USER = "user-1";
    private static final String RECORDING_ID = "22222222-2222-4222-8222-222222222222";
    private static final String LICENSE = "https://creativecommons.org/licenses/by/4.0/";

    private LibraryRepository libraryRepository;
    private ProviderManager providerManager;
    private PreviewCompliance compliance;
    private DownloadSourceStore sourceStore;
    private RecordingSourceService service;

    @BeforeEach
    void setUp() {
        libraryRepository = mock(LibraryRepository.class);
        providerManager = mock(ProviderManager.class);
        compliance = mock(PreviewCompliance.class);
        sourceStore = new DownloadSourceStore();
        service = new RecordingSourceService(libraryRepository, providerManager, compliance, sourceStore,
                new DownloadProperties(), CLOCK);
        when(libraryRepository.findDetail(USER, RECORDING_ID)).thenReturn(Optional.of(row()));
        when(compliance.streamingAllowed()).thenReturn(false);
        when(compliance.unverifiedDetail()).thenReturn("试听条款未核实");
    }

    @Test
    void requiresOwnedLibraryRecordingAndValidId() {
        assertThrows(com.musicbridge.web.InvalidRequestException.class,
                () -> service.sources(USER, "bad"));
        when(libraryRepository.findDetail(USER, RECORDING_ID)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> service.sources(USER, RECORDING_ID));
    }

    @Test
    void classifiesCapabilitiesAndOnlyExposesUsableDownloadSources() {
        when(providerManager.hasAvailableDownloadProvider()).thenReturn(true);
        when(providerManager.hasAvailableMetadataProvider()).thenReturn(true);
        DownloadSourceDescriptor usable = descriptor("archiveorg", true, "item-1/song.flac");
        DownloadSourceDescriptor denied = descriptor("archiveorg", false, "item-2/denied.mp3");
        when(providerManager.searchDownloadSources(any(DownloadQuery.class), any(RequestContext.class)))
                .thenReturn(List.of(usable, denied));
        when(providerManager.lookupMetadata(any(), any(RequestContext.class)))
                .thenReturn(metadataWithStorePage("https://music.apple.com/tw/album/1?i=2"));

        RecordingSourcesResult result = service.sources(USER, RECORDING_ID);

        assertTrue(result.downloadAvailable());
        assertEquals(1, result.downloadSources().size());
        assertNotNull(result.downloadSources().get(0).sourceId());
        assertEquals("DOWNLOAD", result.downloadSources().get(0).capability());
        assertEquals("archiveorg", result.downloadSources().get(0).providerId());
        assertEquals("CC BY 4.0", result.downloadSources().get(0).license());
        assertNull(result.downloadUnavailableReason());
        assertEquals(4, result.capabilities().size());
        RecordingSourcesResult.SourceCapabilityStatus download = capability(result, "DOWNLOAD");
        assertTrue(download.available());
        RecordingSourcesResult.SourceCapabilityStatus preview = capability(result, "PREVIEW");
        assertFalse(preview.available());
        assertEquals("TERMS_UNVERIFIED", preview.reason());
        RecordingSourcesResult.SourceCapabilityStatus store = capability(result, "STORE_PAGE");
        assertTrue(store.available());
        assertEquals("https://music.apple.com/tw/album/1?i=2", store.url());
        RecordingSourcesResult.SourceCapabilityStatus local = capability(result, "LOCAL_FILE");
        assertTrue(local.available());
        assertTrue(sourceStore.find(USER, RECORDING_ID, result.downloadSources().get(0).sourceId(), CLOCK)
                .isPresent());
    }

    @Test
    void disabledProviderReturnsExplicitUnavailableReason() {
        when(providerManager.hasAvailableDownloadProvider()).thenReturn(false);
        when(providerManager.hasAvailableMetadataProvider()).thenReturn(false);

        RecordingSourcesResult result = service.sources(USER, RECORDING_ID);

        assertFalse(result.downloadAvailable());
        assertEquals("PROVIDER_DISABLED", result.downloadUnavailableReason());
        assertEquals("PROVIDER_DISABLED", capability(result, "STORE_PAGE").reason());
    }

    @Test
    void noMatchAndDeniedSourcesAreNotFabricated() {
        when(providerManager.hasAvailableDownloadProvider()).thenReturn(true);
        when(providerManager.searchDownloadSources(any(), any()))
                .thenThrow(ProviderException.noMatch("archiveorg", "none"));
        RecordingSourcesResult none = service.sources(USER, RECORDING_ID);
        assertFalse(none.downloadAvailable());
        assertEquals("NO_DOWNLOAD_SOURCE", none.downloadUnavailableReason());

        org.mockito.Mockito.doReturn(List.of(descriptor("archiveorg", false, "item-2/denied.mp3")))
                .when(providerManager).searchDownloadSources(any(), any());
        RecordingSourcesResult denied = service.sources(USER, RECORDING_ID);
        assertFalse(denied.downloadAvailable());
        assertEquals("DOWNLOAD_NOT_ALLOWED", denied.downloadUnavailableReason());

        org.mockito.Mockito.doReturn(List.of(descriptor("mock-download", true, "mock/song.mp3")))
                .when(providerManager).searchDownloadSources(any(), any());
        RecordingSourcesResult mock = service.sources(USER, RECORDING_ID);
        assertFalse(mock.downloadAvailable(), "Mock 来源不得作为正式下载入口");
        assertEquals("NO_DOWNLOAD_SOURCE", mock.downloadUnavailableReason());
    }

    @Test
    void preservesSpecificDownloadDenialReasons() {
        when(providerManager.hasAvailableDownloadProvider()).thenReturn(true);
        org.mockito.Mockito.doReturn(List.of(new DownloadSourceDescriptor("archiveorg", "Internet Archive",
                null, null, List.of(), null, null, null, null, null, null, null,
                "https://creativecommons.org/licenses/by/4.0/", null,
                "https://archive.org/download/item-1/song.mp3", false, "LICENSE_NOT_ALLOWED")))
                .when(providerManager).searchDownloadSources(any(), any());

        RecordingSourcesResult result = service.sources(USER, RECORDING_ID);

        assertFalse(result.downloadAvailable());
        assertEquals("LICENSE_NOT_ALLOWED", result.downloadUnavailableReason());
        assertEquals("LICENSE_NOT_ALLOWED", capability(result, "DOWNLOAD").reason());
        assertFalse(capability(result, "DOWNLOAD").error().retryable());
    }

    @Test
    void mapsRateLimitAndPreviewComplianceStates() {
        when(providerManager.hasAvailableDownloadProvider()).thenReturn(true);
        when(providerManager.searchDownloadSources(any(), any()))
                .thenThrow(ProviderException.rateLimited("archiveorg", "limited", Duration.ofSeconds(7)));
        when(compliance.streamingAllowed()).thenReturn(true);

        RecordingSourcesResult result = service.sources(USER, RECORDING_ID);

        assertFalse(result.downloadAvailable());
        assertEquals("UPSTREAM_LIMITED", result.downloadUnavailableReason());
        assertEquals(7, result.retryAfterSeconds());
        assertEquals("PREVIEW_ONLY_IN_RECOGNITION", capability(result, "PREVIEW").reason());
        assertFalse(capability(result, "PREVIEW").available());
    }

    @Test
    void storePageMustBeHttpsAppleHost() {
        when(providerManager.hasAvailableDownloadProvider()).thenReturn(false);
        when(providerManager.hasAvailableMetadataProvider()).thenReturn(true);
        when(providerManager.lookupMetadata(any(), any()))
                .thenReturn(metadataWithStorePage("https://evil.example/store"));
        RecordingSourcesResult invalid = service.sources(USER, RECORDING_ID);
        assertFalse(capability(invalid, "STORE_PAGE").available());
        assertEquals("NO_STORE_PAGE", capability(invalid, "STORE_PAGE").reason());
    }

    private static RecordingSourcesResult.SourceCapabilityStatus capability(RecordingSourcesResult result,
                                                                             String name) {
        return result.capabilities().stream().filter(item -> name.equals(item.capability()))
                .findFirst().orElseThrow();
    }

    private static DownloadSourceDescriptor descriptor(String providerId, boolean allowed, String sourceKey) {
        return new DownloadSourceDescriptor(providerId, "Internet Archive", sourceKey,
                "晴天", List.of("周杰伦"), null, "song.flac", "FLAC", "audio/flac",
                1000L, "FLAC 无损音频", "CC BY 4.0", LICENSE,
                "https://archive.org/details/item-1", "https://archive.org/download/item-1/song.flac",
                allowed, allowed ? null : "NOT_ALLOWED");
    }

    private static MetadataRecord metadataWithStorePage(String storePageUrl) {
        return new MetadataRecord(null, null, List.of(), List.of(), List.of(), null, null, storePageUrl);
    }

    private static LibraryRecordingRow row() {
        return new LibraryRecordingRow(NOW, false, "RECOGNITION", RECORDING_ID, "晴天", List.of("周杰伦"),
                269_000, "ORIGINAL", "work-1", "晴天", null, true,
                null, null, null, null, null, null, "叶惠美", LocalDate.of(2003, 1, 1),
                "TW", "official", "CD", true);
    }
}
