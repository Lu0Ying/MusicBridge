package com.musicbridge.provider.acrcloud;

import java.time.Duration;

/**
 * ACRCloud HTTP 响应：状态行、响应体与可选的 Retry-After（秒）。
 * 响应体只在适配器内部解析，不落库、不写日志。
 */
public record AcrCloudApiResponse(int statusCode, String body, Duration retryAfter) {
}
