package com.musicbridge.preview;

import com.musicbridge.library.LibraryRepository;
import com.musicbridge.recognition.CandidateAccessService;
import com.musicbridge.recognition.RecognitionApiException;
import com.musicbridge.security.ResourceNotFoundException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * 试听流代理（契约 C2）：只转发，不转码、不落盘、不缓存字节。
 * <p>安全要点：鉴权与归属校验先于任何上游调用；URL 只取进程内描述符；
 * 同用户并发 1 路，第二路 429；上游超时 504；描述符过期 410；单次上限 2 MiB。</p>
 */
@Service
public class PreviewStreamService {

    private static final String SOURCE = "ITUNES";
    private static final int BUFFER_SIZE = 8 * 1024;

    private final CandidateAccessService accessService;
    private final LibraryRepository libraryRepository;
    private final PreviewDescriptorStore store;
    private final PreviewUpstreamClient upstreamClient;
    private final PreviewProperties properties;
    private final Map<String, Semaphore> permits = new ConcurrentHashMap<>();

    public PreviewStreamService(CandidateAccessService accessService,
                                LibraryRepository libraryRepository,
                                PreviewDescriptorStore store,
                                PreviewUpstreamClient upstreamClient,
                                PreviewProperties properties) {
        this.accessService = accessService;
        this.libraryRepository = libraryRepository;
        this.store = store;
        this.upstreamClient = upstreamClient;
        this.properties = properties;
    }

    public ResponseEntity<StreamingResponseBody> stream(String userId, String recognitionId,
                                                        String candidateId, String rangeHeader) {
        accessService.require(userId, recognitionId, candidateId);
        StoredPreview stored = store.find(candidateId)
                .orElseThrow(RecognitionApiException::previewExpired);
        return proxy(userId, stored, rangeHeader);
    }

    /**
     * 曲库歌曲试听流：归属校验走 user_library，描述符键使用
     * {@code LibraryPreviewService.STORE_KEY_PREFIX + recordingId}，其余代理与限流语义同候选试听。
     */
    public ResponseEntity<StreamingResponseBody> streamRecording(String userId, String recordingId,
                                                                 String rangeHeader) {
        libraryRepository.findDetail(userId, recordingId)
                .orElseThrow(() -> new ResourceNotFoundException("曲目不存在"));
        StoredPreview stored = store.find(LibraryPreviewService.STORE_KEY_PREFIX + recordingId)
                .orElseThrow(RecognitionApiException::previewExpired);
        return proxy(userId, stored, rangeHeader);
    }

    private ResponseEntity<StreamingResponseBody> proxy(String userId, StoredPreview stored,
                                                        String rangeHeader) {
        Semaphore permit = permits.computeIfAbsent(userId, key -> new Semaphore(1));
        if (!permit.tryAcquire()) {
            throw RecognitionApiException.previewBusy();
        }

        PreviewUpstreamClient.UpstreamStream upstream;
        try {
            upstream = upstreamClient.openStream(stored.descriptor().sourceUrl(), rangeHeader);
        } catch (PreviewUpstreamException e) {
            permit.release();
            if (e.kind() == PreviewUpstreamException.Kind.TIMEOUT) {
                throw RecognitionApiException.previewTimeout();
            }
            throw RecognitionApiException.previewUpstreamFailed("试听来源暂不可用");
        }

        try {
            return respond(upstream, rangeHeader, permit);
        } catch (RuntimeException e) {
            upstream.close();
            permit.release();
            throw e;
        }
    }

    private ResponseEntity<StreamingResponseBody> respond(PreviewUpstreamClient.UpstreamStream upstream,
                                                          String rangeHeader, Semaphore permit) {
        if (upstream.status() == 416) {
            String contentRange = upstream.contentRange() == null ? "bytes */0" : upstream.contentRange();
            upstream.close();
            permit.release();
            return ResponseEntity.status(416)
                    .header(HttpHeaders.CONTENT_RANGE, contentRange)
                    .build();
        }
        if (upstream.status() >= 400) {
            throw RecognitionApiException.previewUpstreamFailed("试听来源返回 " + upstream.status());
        }
        if (!PreviewMedia.isPlayable(upstream.contentType())) {
            throw RecognitionApiException.previewUpstreamFailed("试听来源返回非音频内容");
        }
        if (upstream.contentLength() > properties.getMaxBytes()) {
            throw RecognitionApiException.previewUpstreamFailed("试听片段超过 2 MiB 上限");
        }
        // 客户端要了 Range 但上游整段返回，或 206 缺少 Content-Range：都不能当作满足 Range 契约
        if (rangeHeader != null && upstream.status() == 200) {
            throw RecognitionApiException.previewUpstreamFailed("试听来源未按 Range 返回");
        }
        if (upstream.status() == 206 && upstream.contentRange() == null) {
            throw RecognitionApiException.previewUpstreamFailed("试听来源缺少 Content-Range");
        }

        StreamingResponseBody body = output -> {
            try (InputStream in = upstream.body()) {
                byte[] buffer = new byte[BUFFER_SIZE];
                long copied = 0;
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    copied += read;
                    if (copied > properties.getMaxBytes()) {
                        throw new IOException("试听片段超过 2 MiB 上限");
                    }
                    output.write(buffer, 0, read);
                }
                output.flush();
            } finally {
                permit.release();
            }
        };

        ResponseEntity.BodyBuilder builder = ResponseEntity.status(upstream.status())
                .contentType(MediaType.parseMediaType(upstream.contentType()))
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .header("X-Preview-Source", SOURCE);
        if (upstream.contentLength() >= 0) {
            builder.contentLength(upstream.contentLength());
        }
        if (upstream.contentRange() != null) {
            builder.header(HttpHeaders.CONTENT_RANGE, upstream.contentRange());
        }
        return builder.body(body);
    }
}
