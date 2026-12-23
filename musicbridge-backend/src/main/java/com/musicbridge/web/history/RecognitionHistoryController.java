package com.musicbridge.web.history;

import com.musicbridge.recognition.RecognitionHistoryPage;
import com.musicbridge.recognition.RecognitionHistoryService;
import com.musicbridge.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 识别历史只读端点：只返回认证用户自己的真实识别终态记录。
 */
@RestController
@RequestMapping(path = "/api/v1/recognition-history", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Recognition History", description = "识别历史")
public class RecognitionHistoryController {

    private final RecognitionHistoryService service;

    public RecognitionHistoryController(RecognitionHistoryService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(summary = "分页读取当前用户的识别历史")
    public RecognitionHistoryResponse list(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @RequestParam(defaultValue = "0") Integer page,
            @RequestParam(defaultValue = "20") Integer size,
            @RequestParam(required = false) String status) {
        RecognitionHistoryPage result = service.page(authContext.userId(), page, size, status);
        return RecognitionHistoryResponse.from(result);
    }
}
