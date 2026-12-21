package com.musicbridge.web.recognitions;

import com.musicbridge.recognition.CandidateEnrichService;
import com.musicbridge.security.AuthContext;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 候选补全端点。
 * <p>独立于 {@link RecognitionController}：后者的类级 {@code produces=JSON} 无法承载二进制/流响应，
 * 因此候选级端点统一放在独立控制器里。</p>
 */
@RestController
@RequestMapping(path = "/api/v1/recognitions/{recognitionId}/candidates/{candidateId}",
        produces = MediaType.APPLICATION_JSON_VALUE)
public class CandidateEnrichController {

    private final CandidateEnrichService enrichService;

    public CandidateEnrichController(CandidateEnrichService enrichService) {
        this.enrichService = enrichService;
    }

    @PostMapping("/enrich")
    public EnrichResponse enrich(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recognitionId,
            @PathVariable String candidateId) {
        return EnrichResponse.from(enrichService.enrich(authContext.userId(), recognitionId, candidateId));
    }
}
