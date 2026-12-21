package com.musicbridge.media;

import com.musicbridge.metadata.fusion.FusedCover;
import com.musicbridge.recognition.RecognitionApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 封面降级链：探测、按顺序取图、404 与 502 的区分、尺寸白名单。
 * <p>取图实现用桩，聚焦"编排与对外语义"；HTTP 层行为由 RestClientImageFetcherTest 覆盖。</p>
 */
class CoverServiceTest {

    private static final String ITUNES_URL = "https://is1-ssl.mzstatic.com/image/thumb/x/500x500bb.jpg";
    private static final String CAA_URL = "https://coverartarchive.org/release/rel-1/front-500";

    private ImageFetcher imageFetcher;
    private CoverService service;

    @BeforeEach
    void setUp() {
        imageFetcher = mock(ImageFetcher.class);
        service = new CoverService(imageFetcher);
    }

    @Test
    void probeWithoutCandidatesReportsNotFound() {
        CoverService.CoverProbe probe = service.probe(List.of());

        assertFalse(probe.available());
        assertEquals("COVER_NOT_FOUND", probe.reason());
        assertNull(probe.source());
        verifyNoInteractions(imageFetcher);
    }

    @Test
    void probeSuccessKeepsSourceAndSize() {
        when(imageFetcher.probe(ITUNES_URL)).thenReturn(true);

        CoverService.CoverProbe probe = service.probe(List.of(new FusedCover("ITUNES", ITUNES_URL, 600)));

        assertTrue(probe.available());
        assertEquals("ITUNES", probe.source());
        assertEquals(600, probe.size());
        assertNull(probe.reason());
    }

    /** 上游不可达不等于"没有封面"：保留 source 并给出可区分的 reason */
    @Test
    void probeTimeoutKeepsSourceAndReportsUnreachable() {
        when(imageFetcher.probe(ITUNES_URL))
                .thenThrow(new CoverFetchException(CoverFetchException.Kind.TIMEOUT, "封面来源超时"));

        CoverService.CoverProbe probe = service.probe(List.of(new FusedCover("ITUNES", ITUNES_URL, 600)));

        assertFalse(probe.available());
        assertEquals("ITUNES", probe.source());
        assertEquals("COVER_UPSTREAM_UNREACHABLE", probe.reason());
    }

    @Test
    void probeOnlyTouchesTheFirstCandidate() {
        when(imageFetcher.probe(ITUNES_URL)).thenReturn(true);

        service.probe(List.of(new FusedCover("ITUNES", ITUNES_URL, 600),
                new FusedCover("MUSICBRAINZ", CAA_URL, 500)));

        verify(imageFetcher).probe(ITUNES_URL);
    }

    @Test
    void loadReturnsFirstReachableImage() {
        byte[] bytes = "jpeg-bytes".getBytes(StandardCharsets.UTF_8);
        when(imageFetcher.fetch(eq(ITUNES_URL), anyInt())).thenReturn(new FetchedImage(bytes, "image/jpeg"));

        CoverService.CoverImage image = service.load(List.of(new FusedCover("ITUNES", ITUNES_URL, 600)), 500);

        assertEquals("image/jpeg", image.contentType());
        assertEquals("ITUNES", image.source());
        assertEquals(bytes.length, image.bytes().length);
    }

    /** 首个来源失败时继续下一个（iTunes → CAA），成功后如实标注 CAA 来源 */
    @Test
    void loadFallsBackToCoverArtArchive() {
        byte[] bytes = "png-bytes".getBytes(StandardCharsets.UTF_8);
        when(imageFetcher.fetch(eq(ITUNES_URL), anyInt()))
                .thenThrow(new CoverFetchException(CoverFetchException.Kind.TIMEOUT, "封面来源超时"));
        when(imageFetcher.fetch(eq(CAA_URL), anyInt())).thenReturn(new FetchedImage(bytes, "image/png"));

        CoverService.CoverImage image = service.load(List.of(
                new FusedCover("ITUNES", ITUNES_URL, 600),
                new FusedCover("MUSICBRAINZ", CAA_URL, 500)), 500);

        assertEquals("MUSICBRAINZ", image.source());
        assertEquals("image/png", image.contentType());
    }

    @Test
    void loadWithoutCandidatesReturns404() {
        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> service.load(List.of(), 500));

        assertEquals(HttpStatus.NOT_FOUND, exception.status());
        assertEquals("COVER_NOT_FOUND", exception.code());
    }

    /** 全部来源明确 404 才是"没有封面" */
    @Test
    void loadAllNotFoundReturns404() {
        when(imageFetcher.fetch(anyString(), anyInt()))
                .thenThrow(new CoverFetchException(CoverFetchException.Kind.NOT_FOUND, "封面来源返回 404"));

        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> service.load(List.of(new FusedCover("ITUNES", ITUNES_URL, 600)), 500));

        assertEquals(HttpStatus.NOT_FOUND, exception.status());
        assertEquals("COVER_NOT_FOUND", exception.code());
    }

    /** 有来源超时/异常时是"取不到"而不是"没有"，必须 502 且不泄露第三方地址 */
    @Test
    void loadUpstreamFailureReturns502WithoutThirdPartyUrl() {
        when(imageFetcher.fetch(anyString(), anyInt()))
                .thenThrow(new CoverFetchException(CoverFetchException.Kind.TIMEOUT, "封面来源超时"));

        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> service.load(List.of(new FusedCover("ITUNES", ITUNES_URL, 600),
                        new FusedCover("MUSICBRAINZ", CAA_URL, 500)), 500));

        assertEquals(HttpStatus.BAD_GATEWAY, exception.status());
        assertEquals("COVER_UPSTREAM_FAILED", exception.code());
        assertFalse(exception.getMessage().contains("mzstatic"));
        assertFalse(exception.getMessage().contains("coverartarchive"));
    }

    @Test
    void loadRejectsNonWhitelistedSize() {
        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> service.load(List.of(new FusedCover("ITUNES", ITUNES_URL, 600)), 300));

        assertEquals(HttpStatus.BAD_REQUEST, exception.status());
        assertEquals("INVALID_INPUT", exception.code());
        verifyNoInteractions(imageFetcher);
    }

    @Test
    void normalizeSizeDefaultsTo500() {
        assertEquals(500, service.normalizeSize(null));
        assertEquals(250, service.normalizeSize(250));
        assertEquals(500, service.normalizeSize(500));
    }

    @Test
    void resizeRewritesOnlyKnownSizeSegment() {
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/x/500x500bb.jpg",
                service.resize("https://is1-ssl.mzstatic.com/image/thumb/x/100x100bb.jpg", 500));
        assertEquals("https://example.com/plain.jpg",
                service.resize("https://example.com/plain.jpg", 500));
    }
}
