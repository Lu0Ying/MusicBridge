package com.musicbridge.web.recognitions;

import com.musicbridge.recognition.RecognitionConfirmCommand;
import com.musicbridge.recognition.RecognitionConfirmResult;
import com.musicbridge.recognition.RecognitionConfirmService;
import com.musicbridge.recognition.RecognitionSubmitCommand;
import com.musicbridge.recognition.RecognitionSubmitResult;
import com.musicbridge.recognition.RecognitionTaskService;
import com.musicbridge.recognition.RecognitionTaskStatus;
import com.musicbridge.recognition.RecognitionTaskView;
import com.musicbridge.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

/**
 * 识曲任务端点：提交（202）、轮询查询（200）、确认候选（200）。
 */
@RestController
@RequestMapping(path = "/api/v1/recognitions", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Recognitions", description = "异步识曲任务")
public class RecognitionController {

    private static final long POLL_AFTER_MS = 1000L;

    private final RecognitionTaskService service;
    private final RecognitionConfirmService confirmService;

    public RecognitionController(RecognitionTaskService service, RecognitionConfirmService confirmService) {
        this.service = service;
        this.confirmService = confirmService;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "创建异步识曲任务", description = "202 新建；200 命中幂等复用")
    public ResponseEntity<RecognitionSubmitResponse> submit(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @RequestBody RecognitionSubmitCommand request) {
        RecognitionSubmitResult result = service.submit(authContext.userId(), request);
        String pollUrl = "/api/v1/recognitions/" + result.task().id();
        RecognitionSubmitResponse body = new RecognitionSubmitResponse(
                result.task().id(),
                result.task().status().name(),
                result.task().inputType().name(),
                result.deduplicated(),
                result.task().requestedAt(),
                result.task().expiresAt(),
                POLL_AFTER_MS,
                pollUrl);
        if (result.deduplicated()) {
            return ResponseEntity.ok(body);
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .location(URI.create(pollUrl))
                .header(HttpHeaders.RETRY_AFTER, "1")
                .body(body);
    }

    @GetMapping("/{recognitionId}")
    @Operation(summary = "查询识曲任务状态与候选结果")
    public ResponseEntity<RecognitionTaskResponse> get(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recognitionId) {
        RecognitionTaskView view = service.get(authContext.userId(), recognitionId);
        RecognitionTaskResponse body = RecognitionTaskResponse.from(view);
        if (view.task().status() == RecognitionTaskStatus.PENDING
                || view.task().status() == RecognitionTaskStatus.RUNNING) {
            return ResponseEntity.ok().header(HttpHeaders.RETRY_AFTER, "1").body(body);
        }
        return ResponseEntity.ok(body);
    }

    @PostMapping(path = "/{recognitionId}/confirm", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "确认候选并可选入库", description = "任务必须 SUCCEEDED；重复调用幂等")
    public RecognitionConfirmResponse confirm(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recognitionId,
            @RequestBody RecognitionConfirmCommand request) {
        RecognitionConfirmResult result = confirmService.confirm(authContext.userId(), recognitionId, request);
        return RecognitionConfirmResponse.from(result);
    }
}
