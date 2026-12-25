package com.musicbridge.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.web.ApiError;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;

/**
 * 最小 Bearer 会话认证过滤器。
 *
 * <p>只信任 Authorization 头解析出的身份；userId 不来自请求参数或请求体。
 * 浏览器扩展接口（/api/v1/extension/**）改走独立的本地配对令牌头
 * {@code X-MusicBridge-Extension-Token}，并拒绝非扩展 Origin（含任意网页来源）。</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class AuthFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";
    public static final String EXTENSION_TOKEN_HEADER = "X-MusicBridge-Extension-Token";
    private static final String EXTENSION_PATH_PREFIX = "/api/v1/extension/";

    private final SessionService sessionService;
    private final ObjectMapper objectMapper;
    private final ExtensionPairingService extensionPairingService;

    /** Spring 运行时构造：注入扩展配对服务 */
    @Autowired
    public AuthFilter(SessionService sessionService, ExtensionPairingService extensionPairingService,
                      ObjectMapper objectMapper) {
        this.sessionService = sessionService;
        this.extensionPairingService = extensionPairingService;
        this.objectMapper = objectMapper;
    }

    /** 兼容既有测试与仅使用会话认证的场景 */
    public AuthFilter(SessionService sessionService, ObjectMapper objectMapper) {
        this(sessionService, null, objectMapper);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return (!path.startsWith(EXTENSION_PATH_PREFIX) && "OPTIONS".equalsIgnoreCase(request.getMethod()))
                || "/api/v1/auth/login".equals(path)
                || "/health".equals(path)
                || "/ready".equals(path)
                || path.startsWith("/v3/api-docs")
                || path.startsWith("/swagger-ui")
                || "/error".equals(path);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (path.startsWith(EXTENSION_PATH_PREFIX)) {
            authenticateExtension(request, response, filterChain);
            return;
        }
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        Optional<AuthContext> context = Optional.empty();
        if (header != null && header.startsWith(BEARER_PREFIX)) {
            context = sessionService.authenticate(header.substring(BEARER_PREFIX.length()).trim());
        }
        if (context.isPresent()) {
            request.setAttribute(AuthContext.REQUEST_ATTRIBUTE, context.get());
            filterChain.doFilter(request, response);
            return;
        }
        // 本机单用户模式：回环地址未携带有效会话时直接使用本地用户身份（无需登录）
        if (sessionService.localAutoLoginEnabled() && isLoopbackRequest(request)) {
            request.setAttribute(AuthContext.REQUEST_ATTRIBUTE,
                    new AuthContext(sessionService.localUserId(), null, null));
            filterChain.doFilter(request, response);
            return;
        }
        writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHENTICATED",
                "缺少或无效的会话令牌");
    }

    private static boolean isLoopbackRequest(HttpServletRequest request) {
        String address = request.getRemoteAddr();
        if (address == null) {
            return false;
        }
        return "127.0.0.1".equals(address)
                || "0:0:0:0:0:0:0:1".equals(address)
                || "::1".equals(address);
    }

    private void authenticateExtension(HttpServletRequest request, HttpServletResponse response,
                                       FilterChain filterChain) throws ServletException, IOException {
        String origin = request.getHeader("Origin");
        if (origin != null && !isExtensionOrigin(origin)) {
            writeError(response, HttpServletResponse.SC_FORBIDDEN, "FORBIDDEN",
                    "扩展接口不接受浏览器网页来源");
            return;
        }
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }
        String token = request.getHeader(EXTENSION_TOKEN_HEADER);
        if (extensionPairingService == null || !extensionPairingService.verify(token)) {
            writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "EXTENSION_UNAUTHORIZED",
                    "缺少或无效的扩展配对令牌");
            return;
        }
        request.setAttribute(AuthContext.REQUEST_ATTRIBUTE,
                new AuthContext(extensionPairingService.boundUserId(), "extension", null));
        filterChain.doFilter(request, response);
    }

    private static boolean isExtensionOrigin(String origin) {
        String value = origin.toLowerCase(Locale.ROOT);
        return value.startsWith("chrome-extension://") || value.startsWith("moz-extension://");
    }

    private void writeError(HttpServletResponse response, int status, String code, String message)
            throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getWriter(), new ApiError(code, message, null));
    }
}
