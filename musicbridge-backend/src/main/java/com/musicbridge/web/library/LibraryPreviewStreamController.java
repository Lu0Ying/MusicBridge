package com.musicbridge.web.library;

import com.musicbridge.preview.PreviewStreamService;
import com.musicbridge.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * 曲库歌曲试听流端点：与候选试听流相同，只转发字节、不落盘、不转码。
 * <p>独立于 JSON 控制器，因为本端点不返回 JSON。</p>
 */
@RestController
@RequestMapping("/api/v1/library/recordings/{recordingId}")
public class LibraryPreviewStreamController {

    private final PreviewStreamService streamService;

    public LibraryPreviewStreamController(PreviewStreamService streamService) {
        this.streamService = streamService;
    }

    @GetMapping("/preview/stream")
    @Operation(summary = "流式转发曲库歌曲试听片段", description = "鉴权与曲库归属校验先于上游请求；支持 Range")
    public ResponseEntity<StreamingResponseBody> stream(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recordingId,
            @RequestHeader(name = HttpHeaders.RANGE, required = false) String range) {
        return streamService.streamRecording(authContext.userId(), recordingId, range);
    }
}
