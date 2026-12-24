package com.musicbridge.webcontext;

import com.musicbridge.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 桌面端网页上下文端点（Bearer 用户会话）：读取扩展上下文、关联/解除关联已有 Recording。
 */
@RestController
@RequestMapping(path = "/api/v1/web-contexts", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "WebContexts", description = "浏览器网页上下文管理")
public class WebContextController {

    private final WebContextService service;

    public WebContextController(WebContextService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(summary = "分页读取当前用户的网页上下文（可按 recordingId 过滤）")
    public WebContextService.WebContextPage list(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @RequestParam(defaultValue = "0") Integer page,
            @RequestParam(defaultValue = "20") Integer size,
            @RequestParam(required = false) String recordingId) {
        return service.page(authContext.userId(), page, size, recordingId);
    }

    @GetMapping("/{contextId}")
    @Operation(summary = "读取单条网页上下文")
    public WebContextService.WebContextView get(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String contextId) {
        return service.get(authContext.userId(), contextId);
    }

    @PostMapping(path = "/{contextId}/link", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "将网页上下文关联到当前用户曲库中的 Recording",
            description = "只允许关联当前用户曲库内歌曲；重复关联同一 Recording 幂等")
    public WebContextService.WebContextView link(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String contextId,
            @RequestBody LinkRequest request) {
        if (request == null || request.recordingId() == null || request.recordingId().isBlank()) {
            throw new com.musicbridge.web.InvalidRequestException("recordingId 不能为空");
        }
        return service.linkRecording(authContext.userId(), contextId, request.recordingId());
    }

    @DeleteMapping("/{contextId}/link")
    @Operation(summary = "解除网页上下文与 Recording 的关联（不删除上下文）")
    public WebContextService.WebContextView unlink(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String contextId) {
        return service.unlinkRecording(authContext.userId(), contextId);
    }

    public record LinkRequest(String recordingId) {
    }
}
