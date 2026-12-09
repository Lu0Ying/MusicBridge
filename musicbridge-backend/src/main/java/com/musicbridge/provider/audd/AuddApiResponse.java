package com.musicbridge.provider.audd;

import java.time.Duration;

/**
 * AudD HTTP 原始响应：状态码、响应体与 Retry-After。
 * <p>响应体只在适配器内部解析，不写日志、不落库。</p>
 */
public record AuddApiResponse(int statusCode, String body, Duration retryAfter) {
}
