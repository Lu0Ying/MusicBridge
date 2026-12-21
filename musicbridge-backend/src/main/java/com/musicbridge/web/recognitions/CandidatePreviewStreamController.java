package com.musicbridge.web.recognitions;

import com.musicbridge.preview.PreviewStreamService;
import com.musicbridge.security.AuthContext;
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
 * 试听流端点（契约 C2）：直接转发上游字节，无临时文件、无转码。
 * <p>与 `/preview` 分开成两个控制器，因为本端点不返回 JSON，
 * 不能共用类级 {@code produces=application/json}。</p>
 */
@RestController
@RequestMapping("/api/v1/recognitions/{recognitionId}/candidates/{candidateId}")
public class CandidatePreviewStreamController {

    private final PreviewStreamService streamService;

    public CandidatePreviewStreamController(PreviewStreamService streamService) {
        this.streamService = streamService;
    }

    @GetMapping("/preview/stream")
    public ResponseEntity<StreamingResponseBody> stream(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recognitionId,
            @PathVariable String candidateId,
            @RequestHeader(name = HttpHeaders.RANGE, required = false) String range) {
        return streamService.stream(authContext.userId(), recognitionId, candidateId, range);
    }
}
