package com.musicbridge.preview;

import com.musicbridge.library.LibraryRecordingRow;
import com.musicbridge.library.LibraryRepository;
import com.musicbridge.provider.preview.PreviewDescriptor;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.recognition.CandidateAccessService;
import com.musicbridge.recognition.CandidateContext;
import com.musicbridge.recognition.RecognitionApiException;
import com.musicbridge.recognition.RecognitionCandidateRecord;
import com.musicbridge.recognition.RecognitionTaskRecord;
import com.musicbridge.recognition.RecognitionTaskStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 试听流代理：Range 语义、错误映射、并发限制、无临时文件。
 * <p>上游用桩返回字节流，因此本类属于"桩集成"证据，不代表 Apple 的真实响应。</p>
 */
class PreviewStreamServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-21T00:00:00Z");
    private static final String TASK_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String CANDIDATE_ID = "11111111-1111-4111-8111-111111111111";
    private static final String SOURCE_URL = "https://audio-ssl.itunes.apple.com/itunes-assets/preview.m4a";

    private CandidateAccessService accessService;
    private LibraryRepository libraryRepository;
    private PreviewUpstreamClient upstreamClient;
    private PreviewProperties properties;
    private PreviewDescriptorStore store;
    private PreviewStreamService service;

    @BeforeEach
    void setUp() {
        accessService = mock(CandidateAccessService.class);
        libraryRepository = mock(LibraryRepository.class);
        upstreamClient = mock(PreviewUpstreamClient.class);
        properties = new PreviewProperties();
        properties.setTermsVerified(true);
        store = new PreviewDescriptorStore(properties, java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));
        service = new PreviewStreamService(accessService, libraryRepository, store, upstreamClient, properties);

        when(accessService.require("local-user", TASK_ID, CANDIDATE_ID))
                .thenReturn(new CandidateContext(task(), candidate()));
        store.put(CANDIDATE_ID, PreviewDescriptor.available(SOURCE_URL, "TW", 30, "audio/mp4"));
    }

    @Test
    void rangeRequestReturns206WithContentRange() throws Exception {
        byte[] payload = new byte[1024];
        when(upstreamClient.openStream(SOURCE_URL, "bytes=0-1023"))
                .thenReturn(stream(206, "audio/mp4", 1024, "bytes 0-1023/30000", payload));

        ResponseEntity<StreamingResponseBody> response = service.stream("local-user", TASK_ID, CANDIDATE_ID,
                "bytes=0-1023");

        assertEquals(206, response.getStatusCode().value());
        assertEquals("bytes 0-1023/30000", response.getHeaders().getFirst(HttpHeaders.CONTENT_RANGE));
        assertEquals("bytes", response.getHeaders().getFirst(HttpHeaders.ACCEPT_RANGES));
        assertEquals(1024L, response.getHeaders().getContentLength());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        response.getBody().writeTo(out);
        assertEquals(1024, out.size());
    }

    @Test
    void successResponseCarriesSafetyHeaders() {
        when(upstreamClient.openStream(SOURCE_URL, null))
                .thenReturn(stream(200, "audio/mp4", 512, null, new byte[512]));

        ResponseEntity<StreamingResponseBody> response = service.stream("local-user", TASK_ID, CANDIDATE_ID, null);

        assertEquals(200, response.getStatusCode().value());
        assertEquals("no-store", response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL));
        assertEquals("inline", response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION));
        assertEquals("ITUNES", response.getHeaders().getFirst("X-Preview-Source"));
        assertEquals("audio/mp4", response.getHeaders().getContentType().toString());
    }

    @Test
    void unsatisfiableRangeReturns416WithTotal() {
        when(upstreamClient.openStream(SOURCE_URL, "bytes=999999-"))
                .thenReturn(new PreviewUpstreamClient.UpstreamStream(416, "audio/mp4", -1,
                        "bytes */30000", "bytes", null));

        ResponseEntity<StreamingResponseBody> response = service.stream("local-user", TASK_ID, CANDIDATE_ID,
                "bytes=999999-");

        assertEquals(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE.value(), response.getStatusCode().value());
        assertEquals("bytes */30000", response.getHeaders().getFirst(HttpHeaders.CONTENT_RANGE));
    }

    @Test
    void upstreamErrorReturns502() {
        when(upstreamClient.openStream(any(), any()))
                .thenReturn(new PreviewUpstreamClient.UpstreamStream(500, "text/html", -1, null, null, null));

        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> service.stream("local-user", TASK_ID, CANDIDATE_ID, null));

        assertEquals(HttpStatus.BAD_GATEWAY, exception.status());
        assertEquals("PREVIEW_UPSTREAM_FAILED", exception.code());
        assertTrue(!exception.getMessage().contains("http"));
    }

    @Test
    void upstreamTimeoutReturns504() {
        when(upstreamClient.openStream(any(), any()))
                .thenThrow(new PreviewUpstreamException(PreviewUpstreamException.Kind.TIMEOUT, "超时"));

        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> service.stream("local-user", TASK_ID, CANDIDATE_ID, null));

        assertEquals(HttpStatus.GATEWAY_TIMEOUT, exception.status());
        assertEquals("PREVIEW_TIMEOUT", exception.code());
    }

    @Test
    void libraryRecordingRangeRequestUsesSameProxySemantics() throws Exception {
        when(libraryRepository.findDetail("local-user", CANDIDATE_ID))
                .thenReturn(Optional.of(new LibraryRecordingRow(NOW, false, "RECOGNITION", CANDIDATE_ID,
                        "夜曲", List.of("周杰伦"), 225_000, "ORIGINAL", "work-1", "夜曲", null, true,
                        null, null, null, null, null, null, null, null, null, null, null, false)));
        store.put(LibraryPreviewService.STORE_KEY_PREFIX + CANDIDATE_ID,
                PreviewDescriptor.available(SOURCE_URL, "TW", 30, "audio/mp4"));
        byte[] payload = new byte[256];
        when(upstreamClient.openStream(SOURCE_URL, "bytes=256-511"))
                .thenReturn(stream(206, "audio/mp4", 256, "bytes 256-511/30000", payload));

        ResponseEntity<StreamingResponseBody> response = service.streamRecording("local-user", CANDIDATE_ID,
                "bytes=256-511");

        assertEquals(206, response.getStatusCode().value());
        assertEquals("bytes 256-511/30000", response.getHeaders().getFirst(HttpHeaders.CONTENT_RANGE));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        response.getBody().writeTo(out);
        assertEquals(256, out.size());
    }

    @Test
    void libraryRecordingNotOwnedByUserIsRejectedBeforeStoreLookup() {
        when(libraryRepository.findDetail("local-user", CANDIDATE_ID)).thenReturn(Optional.empty());

        assertThrows(com.musicbridge.security.ResourceNotFoundException.class,
                () -> service.streamRecording("local-user", CANDIDATE_ID, null));
    }

    @Test
    void expiredReferenceReturns410() {
        PreviewDescriptorStore emptyStore = new PreviewDescriptorStore(properties,
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));
        PreviewStreamService emptyService = new PreviewStreamService(accessService, libraryRepository, emptyStore, upstreamClient,
                properties);

        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> emptyService.stream("local-user", TASK_ID, CANDIDATE_ID, null));

        assertEquals(HttpStatus.GONE, exception.status());
        assertEquals("PREVIEW_EXPIRED", exception.code());
    }

    /** 同一用户只允许一路：第二路 429，第一路结束后可再次请求 */
    @Test
    void concurrentSecondStreamReturns429ThenRecovers() throws Exception {
        when(upstreamClient.openStream(any(), any()))
                .thenReturn(stream(200, "audio/mp4", 128, null, new byte[128]));

        ResponseEntity<StreamingResponseBody> first = service.stream("local-user", TASK_ID, CANDIDATE_ID, null);
        RecognitionApiException busy = assertThrows(RecognitionApiException.class,
                () -> service.stream("local-user", TASK_ID, CANDIDATE_ID, null));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, busy.status());
        assertEquals("PREVIEW_BUSY", busy.code());

        first.getBody().writeTo(new ByteArrayOutputStream());

        ResponseEntity<StreamingResponseBody> again = service.stream("local-user", TASK_ID, CANDIDATE_ID, null);
        assertNotNull(again.getBody());
        again.getBody().writeTo(new ByteArrayOutputStream());
    }

    /** 客户端要 Range 但上游整段返回 200：不能当成 206 交付 */
    @Test
    void upstreamIgnoringRangeReturns502() {
        when(upstreamClient.openStream(any(), any()))
                .thenReturn(stream(200, "audio/mp4", 1024, null, new byte[1024]));

        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> service.stream("local-user", TASK_ID, CANDIDATE_ID, "bytes=0-1023"));

        assertEquals("PREVIEW_UPSTREAM_FAILED", exception.code());
    }

    @Test
    void oversizedPayloadReturns502() {
        long tooLarge = 2L * 1024 * 1024 + 1;
        when(upstreamClient.openStream(any(), any()))
                .thenReturn(new PreviewUpstreamClient.UpstreamStream(200, "audio/mp4", tooLarge, null, "bytes",
                        new ByteArrayInputStream(new byte[16])));

        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> service.stream("local-user", TASK_ID, CANDIDATE_ID, null));

        assertEquals("PREVIEW_UPSTREAM_FAILED", exception.code());
    }

    @Test
    void nonAudioPayloadReturns502() {
        when(upstreamClient.openStream(any(), any()))
                .thenReturn(stream(200, "text/html", 16, null, new byte[16]));

        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> service.stream("local-user", TASK_ID, CANDIDATE_ID, null));

        assertEquals("PREVIEW_UPSTREAM_FAILED", exception.code());
    }

    /** 不上传临时文件：流式转发只经过内存缓冲 */
    @Test
    void streamingWritesNoTempFiles() throws Exception {
        Set<String> before = tempFiles();
        when(upstreamClient.openStream(any(), any()))
                .thenReturn(stream(200, "audio/mp4", 4096, null, new byte[4096]));

        ResponseEntity<StreamingResponseBody> response = service.stream("local-user", TASK_ID, CANDIDATE_ID, null);
        response.getBody().writeTo(new ByteArrayOutputStream());

        assertEquals(before, tempFiles());
    }

    private PreviewUpstreamClient.UpstreamStream stream(int status, String contentType, long length,
                                                        String contentRange, byte[] payload) {
        return new PreviewUpstreamClient.UpstreamStream(status, contentType, length, contentRange, "bytes",
                new ByteArrayInputStream(payload));
    }

    private Set<String> tempFiles() throws Exception {
        Path tmp = Path.of(System.getProperty("java.io.tmpdir"));
        try (Stream<Path> files = Files.list(tmp)) {
            return files.map(path -> path.getFileName().toString()).collect(Collectors.toSet());
        }
    }

    private RecognitionTaskRecord task() {
        return new RecognitionTaskRecord(TASK_ID, "local-user", RecognitionInputType.AUDIO_FINGERPRINT,
                null, null, "f".repeat(64), "dedupe", null, RecognitionTaskStatus.SUCCEEDED,
                "audd", 1, null, null, 1, 0, "trace", NOW, NOW, NOW, NOW.plusSeconds(86_400));
    }

    private RecognitionCandidateRecord candidate() {
        return new RecognitionCandidateRecord(CANDIDATE_ID, TASK_ID, 0, "晴天", List.of("周杰倫"),
                "葉惠美", 269_000, null, new BigDecimal("0.920"),
                Map.of("ISRC", "TW-A12-03-00001"), null, NOW);
    }
}
