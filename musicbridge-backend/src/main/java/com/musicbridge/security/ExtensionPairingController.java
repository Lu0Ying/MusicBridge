package com.musicbridge.security;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * 扩展配对令牌管理（仅桌面端已登录会话可访问）：
 * 返回本地配对令牌供用户填入浏览器扩展；令牌不是第三方 Provider Key，也不会回传给扩展。
 */
@RestController
@RequestMapping(path = "/api/v1/extension-pairing", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "ExtensionPairing", description = "浏览器扩展本地配对")
public class ExtensionPairingController {

    private final ExtensionPairingService pairingService;

    public ExtensionPairingController(ExtensionPairingService pairingService) {
        this.pairingService = pairingService;
    }

    @GetMapping
    @Operation(summary = "读取本地扩展配对令牌与连接说明")
    public PairingResponse get() {
        return new PairingResponse(pairingService.getOrCreateToken(),
                pairingService.boundUserId(), new ExtensionEndpoint(true, "GET /api/v1/extension/status"));
    }

    @PostMapping("/regenerate")
    @Operation(summary = "重置扩展配对令牌（旧令牌立即失效）")
    public PairingResponse regenerate(@RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext) {
        return new PairingResponse(pairingService.regenerateToken(),
                authContext.userId(), new ExtensionEndpoint(true, "GET /api/v1/extension/status"));
    }

    public record ExtensionEndpoint(boolean available, String statusPath) {
    }

    public record PairingResponse(String token, String boundUserId, ExtensionEndpoint extensionEndpoint) {
    }
}
