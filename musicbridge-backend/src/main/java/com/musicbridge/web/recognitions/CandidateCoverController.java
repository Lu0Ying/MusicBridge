package com.musicbridge.web.recognitions;

import com.musicbridge.media.CoverService;
import com.musicbridge.recognition.CandidateEnrichService;
import com.musicbridge.security.AuthContext;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 候选封面端点（契约 §2、B1）。
 * <p>只做二进制转发：Content-Type 取白名单值、{@code no-store}、Content-Length 为本次实际字节数，
 * 不落盘、不转存、不生成缩略图。没有封面时由 {@code CoverService} 抛 404，占位图交给桌面端。</p>
 */
@RestController
@RequestMapping("/api/v1/recognitions/{recognitionId}/candidates/{candidateId}")
public class CandidateCoverController {

    private final CandidateEnrichService enrichService;

    public CandidateCoverController(CandidateEnrichService enrichService) {
        this.enrichService = enrichService;
    }

    /**
     * 不声明 {@code produces}：桌面端主进程可能不带 Accept，
     * 限定 produces 会让空 Accept 落入 406；Content-Type 由响应头显式给出并受白名单约束。
     */
    @GetMapping("/cover")
    public ResponseEntity<byte[]> cover(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recognitionId,
            @PathVariable String candidateId,
            @RequestParam(name = "size", required = false) Integer size) {
        CoverService.CoverImage image = enrichService.loadCover(authContext.userId(),
                recognitionId, candidateId, size);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(image.contentType()))
                .cacheControl(CacheControl.noStore())
                .contentLength(image.bytes().length)
                .header("X-Cover-Source", image.source())
                .body(image.bytes());
    }
}
