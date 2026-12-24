package com.musicbridge.webcontext;

import com.musicbridge.library.LibraryService;
import com.musicbridge.security.AuthContext;
import com.musicbridge.security.ExtensionPairingService;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.web.InvalidRequestException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * 浏览器扩展端点：只能凭扩展配对令牌访问（AuthFilter 校验 X-MusicBridge-Extension-Token
 * 与扩展 Origin），不接受任意网页来源。能力限定为状态查询、上下文提交/读取与快捷收藏。
 */
@RestController
@RequestMapping(path = "/api/v1/extension", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Extension", description = "浏览器扩展受限接口")
public class ExtensionApiController {

    private final WebContextService webContextService;
    private final LibraryService libraryService;
    private final ExtensionPairingService pairingService;

    public ExtensionApiController(WebContextService webContextService,
                                  LibraryService libraryService,
                                  ExtensionPairingService pairingService) {
        this.webContextService = webContextService;
        this.libraryService = libraryService;
        this.pairingService = pairingService;
    }

    @GetMapping("/status")
    @Operation(summary = "扩展连接状态（令牌有效时可达）")
    public StatusResponse status(@RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext) {
        return new StatusResponse(true, authContext.userId(), Instant.now(),
                webContextService.count(authContext.userId()));
    }

    @PostMapping(path = "/contexts", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "提交当前网页上下文（clientContextId 幂等去重）")
    public ResponseEntity<CreateResponse> create(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @RequestBody WebContextService.CreateCommand command) {
        WebContextService.CreateResult result = webContextService.create(authContext.userId(), command);
        WebContextService.WebContextView view = webContextService.get(authContext.userId(),
                result.record().id());
        CreateResponse body = new CreateResponse(view, result.deduplicated());
        return ResponseEntity.status(result.deduplicated() ? HttpStatus.OK : HttpStatus.CREATED).body(body);
    }

    @GetMapping("/contexts")
    @Operation(summary = "读取最近提交的网页上下文")
    public WebContextService.WebContextPage list(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @RequestParam(defaultValue = "0") Integer page,
            @RequestParam(defaultValue = "20") Integer size) {
        return webContextService.page(authContext.userId(), page, size, null);
    }

    @GetMapping("/contexts/{contextId}")
    @Operation(summary = "读取单条网页上下文（含关联的 MusicBridge 内容）")
    public WebContextService.WebContextView get(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String contextId) {
        return webContextService.get(authContext.userId(), contextId);
    }

    @PutMapping("/contexts/{contextId}/favorite")
    @Operation(summary = "收藏该上下文已关联的曲目（幂等）")
    public WebContextService.WebContextView favorite(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String contextId) {
        WebContextService.WebContextView view = webContextService.get(authContext.userId(), contextId);
        return updateFavorite(authContext.userId(), view, true);
    }

    @DeleteMapping("/contexts/{contextId}/favorite")
    @Operation(summary = "取消收藏该上下文已关联的曲目（不删除曲库条目）")
    public WebContextService.WebContextView unfavorite(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String contextId) {
        WebContextService.WebContextView view = webContextService.get(authContext.userId(), contextId);
        return updateFavorite(authContext.userId(), view, false);
    }

    private WebContextService.WebContextView updateFavorite(String userId,
                                                            WebContextService.WebContextView view,
                                                            boolean favorite) {
        if (view.recordingId() == null) {
            throw new InvalidRequestException("该网页上下文尚未关联 MusicBridge 曲目");
        }
        libraryService.updateFavorite(userId, view.recordingId(), favorite);
        return webContextService.get(userId, view.id());
    }

    public record StatusResponse(boolean connected, String userId, Instant serverTime,
                                 long contextCount) {
    }

    public record CreateResponse(WebContextService.WebContextView context, boolean deduplicated) {
    }
}
