package com.musicbridge.web.recognitions;

import com.musicbridge.preview.PreviewAvailability;
import com.musicbridge.preview.PreviewService;
import com.musicbridge.security.AuthContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 试听能力端点（契约 §4、C1）。
 * <p>"没有试听"是正常业务结果，用 200 + {@code available=false} + {@code reason} 表达；
 * 4xx/5xx 只留给鉴权、参数、归属与真的上游故障。</p>
 */
@RestController
@RequestMapping(path = "/api/v1/recognitions/{recognitionId}/candidates/{candidateId}",
        produces = "application/json")
public class CandidatePreviewController {

    private final PreviewService previewService;

    public CandidatePreviewController(PreviewService previewService) {
        this.previewService = previewService;
    }

    @GetMapping("/preview")
    public PreviewResponse preview(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recognitionId,
            @PathVariable String candidateId) {
        PreviewAvailability availability = previewService.describe(authContext.userId(),
                recognitionId, candidateId);
        return PreviewResponse.from(availability);
    }
}
