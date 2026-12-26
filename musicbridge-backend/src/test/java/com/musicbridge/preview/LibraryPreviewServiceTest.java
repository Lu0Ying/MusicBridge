package com.musicbridge.preview;

import com.musicbridge.library.LibraryRecordingRow;
import com.musicbridge.library.LibraryRepository;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.preview.PreviewDescriptor;
import com.musicbridge.provider.preview.PreviewUnavailableReason;
import com.musicbridge.security.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 曲库歌曲试听：复用候选试听的合规开关、Provider 仲裁与描述符存储，
 * 额外区分本地导入（LOCAL_FILE_ONLY）与曲库归属。
 */
class LibraryPreviewServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-26T08:00:00Z");
    private static final String USER = "local-user";
    private static final String RECORDING_ID = "22222222-2222-4222-8222-222222222222";
    private static final String SOURCE_URL =
            "https://audio-ssl.itunes.apple.com/itunes-assets/preview.m4a";

    private LibraryRepository libraryRepository;
    private ProviderManager providerManager;
    private PreviewUpstreamClient upstreamClient;
    private PreviewProperties properties;
    private PreviewDescriptorStore store;
    private LibraryPreviewService service;

    @BeforeEach
    void setUp() {
        libraryRepository = mock(LibraryRepository.class);
        providerManager = mock(ProviderManager.class);
        upstreamClient = mock(PreviewUpstreamClient.class);
        properties = new PreviewProperties();
        properties.setTermsVerified(true);
        store = new PreviewDescriptorStore(properties, Clock.fixed(NOW, ZoneOffset.UTC));
        service = new LibraryPreviewService(libraryRepository, providerManager, store,
                new PreviewCompliance(properties), upstreamClient);

        when(libraryRepository.findDetail(USER, RECORDING_ID))
                .thenReturn(Optional.of(row("RECOGNITION")));
        when(libraryRepository.findExternalIds(List.of(RECORDING_ID)))
                .thenReturn(Map.of(RECORDING_ID, Map.of("ISRC", "TW-A12-00-00001")));
    }

    @Test
    void localImportRecordingReturnsLocalFileOnlyWithoutProviderCall() {
        when(libraryRepository.findDetail(USER, RECORDING_ID))
                .thenReturn(Optional.of(row("LOCAL_IMPORT")));

        PreviewAvailability availability = service.describe(USER, RECORDING_ID);

        assertFalse(availability.available());
        assertEquals("LOCAL_FILE_ONLY", availability.reason());
        assertFalse(availability.downloadAllowed());
        verifyNoInteractions(providerManager);
        verifyNoInteractions(upstreamClient);
    }

    @Test
    void unverifiedTermsReturnUnavailableWithoutProviderCall() {
        properties.setTermsVerified(false);

        PreviewAvailability availability = service.describe(USER, RECORDING_ID);

        assertFalse(availability.available());
        assertEquals("TERMS_UNVERIFIED", availability.reason());
        assertTrue(availability.detail().contains("INDEPENDENT_ENTERTAINMENT_UNCONFIRMED"));
        verifyNoInteractions(providerManager);
        verifyNoInteractions(upstreamClient);
    }

    @Test
    void availablePreviewUsesLibraryStreamPath() {
        when(providerManager.describePreview(any(), any()))
                .thenReturn(PreviewDescriptor.available(SOURCE_URL, "TW", 30, "audio/mp4"));
        when(upstreamClient.probe(SOURCE_URL)).thenReturn(true);

        PreviewAvailability availability = service.describe(USER, RECORDING_ID);

        assertTrue(availability.available());
        assertEquals("ITUNES", availability.source());
        assertEquals("TW", availability.region());
        assertEquals(30, availability.durationSeconds());
        assertFalse(availability.downloadAllowed());
        assertEquals("/api/v1/library/recordings/" + RECORDING_ID + "/preview/stream",
                availability.streamUrl());
        assertFalse(availability.streamUrl().contains("itunes.apple.com"));
        assertTrue(store.find(LibraryPreviewService.STORE_KEY_PREFIX + RECORDING_ID).isPresent());
    }

    @Test
    void storedReferenceIsReused() {
        when(providerManager.describePreview(any(), any()))
                .thenReturn(PreviewDescriptor.available(SOURCE_URL, "TW", 30, "audio/mp4"));
        when(upstreamClient.probe(SOURCE_URL)).thenReturn(true);

        service.describe(USER, RECORDING_ID);
        PreviewAvailability second = service.describe(USER, RECORDING_ID);

        verify(providerManager, times(1)).describePreview(any(), any());
        verify(upstreamClient, times(1)).probe(SOURCE_URL);
        assertTrue(second.available());
    }

    @Test
    void unavailableDescriptorIsNormalResult() {
        when(providerManager.describePreview(any(), any()))
                .thenReturn(PreviewDescriptor.unavailable(PreviewUnavailableReason.NO_PREVIEW_FOUND,
                        "ITUNES_PREVIEW_URL_ABSENT"));

        PreviewAvailability availability = service.describe(USER, RECORDING_ID);

        assertFalse(availability.available());
        assertEquals("NO_PREVIEW_FOUND", availability.reason());
        verifyNoInteractions(upstreamClient);
    }

    @Test
    void providerRateLimitMapsToUpstreamLimited() {
        when(providerManager.describePreview(any(), any()))
                .thenThrow(ProviderException.rateLimited("itunes", "限流", Duration.ofSeconds(9)));

        PreviewAvailability availability = service.describe(USER, RECORDING_ID);

        assertFalse(availability.available());
        assertEquals("UPSTREAM_LIMITED", availability.reason());
        assertEquals(9, availability.retryAfterSeconds());
    }

    @Test
    void recordingOutsideUserLibraryIsNotFound() {
        when(libraryRepository.findDetail(USER, RECORDING_ID)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> service.describe(USER, RECORDING_ID));
        verifyNoInteractions(providerManager);
    }

    @Test
    void invalidRecordingIdIsRejected() {
        assertThrows(com.musicbridge.web.InvalidRequestException.class,
                () -> service.describe(USER, "../not-a-uuid"));
    }

    private static LibraryRecordingRow row(String source) {
        return new LibraryRecordingRow(NOW, false, source, RECORDING_ID, "夜曲", List.of("周杰伦"),
                225_000, "ORIGINAL", "work-1", "夜曲", null, true,
                null, null, null, null, null, null, null, null, null, null, null, false);
    }
}
