package com.musicbridge.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.musicbridge.error.ErrorCatalog;
import com.musicbridge.error.ErrorSanitizer;
import com.musicbridge.error.UserError;

import java.time.Instant;
import java.util.Map;

/**
 * 统一错误响应体（M7 扩展）：保留旧 code/message/providerId 字段，并补齐 retryable/details/source/timestamp。
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record ApiError(String code,
                       String message,
                       String providerId,
                       boolean retryable,
                       Map<String, Object> details,
                       String source,
                       String timestamp) {

    public ApiError {
        details = details == null ? Map.of() : Map.copyOf(details);
        timestamp = timestamp == null || timestamp.isBlank() ? Instant.now().toString() : timestamp;
    }

    /** 兼容旧调用：按错误目录自动补全中文文案、retryable 与来源 */
    public ApiError(String code, String message, String providerId) {
        this(code, normalizeMessage(code, message), providerId,
                ErrorCatalog.retryable(code), Map.of(), ErrorCatalog.sourceOf(code),
                Instant.now().toString());
    }

    public static ApiError from(UserError error, String providerId) {
        if (error == null) {
            return new ApiError("UNKNOWN_ERROR", "操作失败，请稍后重试", providerId);
        }
        return new ApiError(error.code(), error.message(), providerId, error.retryable(),
                error.details(), error.source(), error.timestamp());
    }

    private static String normalizeMessage(String code, String fallback) {
        if (fallback != null && !fallback.isBlank()) {
            return ErrorSanitizer.sanitizeMessage(fallback);
        }
        String known = ErrorCatalog.messageOf(code);
        return known != null && !known.isBlank() ? known : "操作失败，请稍后重试";
    }
}
