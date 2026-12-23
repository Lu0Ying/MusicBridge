package com.musicbridge.web.lyricsdraft;

import com.musicbridge.lyricsdraft.LyricsDraftPage;
import com.musicbridge.lyricsdraft.LyricsDraftService;
import com.musicbridge.lyricsdraft.LyricsDraftView;
import com.musicbridge.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * M7 AI 原创歌词草稿端点：显式生成、列表、详情、编辑和删除；草稿与原始歌词隔离。
 */
@RestController
@RequestMapping(path = "/api/v1/lyrics-drafts", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Lyrics Drafts", description = "AI 原创歌词草稿")
public class LyricsDraftController {

    private final LyricsDraftService service;

    public LyricsDraftController(LyricsDraftService service) {
        this.service = service;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "生成原创歌词草稿（功能默认关闭，必须用户主动触发）")
    public ResponseEntity<LyricsDraftView> generate(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @RequestBody(required = false) LyricsDraftService.GenerateRequest request) {
        LyricsDraftView view = service.generate(authContext.userId(), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @GetMapping
    @Operation(summary = "分页读取当前用户的 AI 歌词草稿，可按 Recording 关联筛选")
    public LyricsDraftPage list(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @RequestParam(defaultValue = "0") Integer page,
            @RequestParam(defaultValue = "20") Integer size,
            @RequestParam(required = false) String recordingId) {
        return service.list(authContext.userId(), page, size, recordingId);
    }

    @GetMapping("/{draftId}")
    @Operation(summary = "查看当前用户的歌词草稿详情")
    public LyricsDraftView get(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String draftId) {
        return service.get(authContext.userId(), draftId);
    }

    @PatchMapping(path = "/{draftId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "编辑草稿内容（不修改原始歌词、翻译或音译）")
    public LyricsDraftView update(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String draftId,
            @RequestBody(required = false) UpdateRequest request) {
        return service.update(authContext.userId(), draftId, request == null ? null : request.content());
    }

    @DeleteMapping("/{draftId}")
    @Operation(summary = "删除当前用户的歌词草稿（不影响曲库、收藏、歌单与原始歌词）")
    public ResponseEntity<Void> delete(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String draftId) {
        service.delete(authContext.userId(), draftId);
        return ResponseEntity.noContent().build();
    }

    public record UpdateRequest(String content) {
    }
}
