package com.musicbridge.error;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * M7 统一用户可读错误模型：稳定错误码、中文说明、可重试标记、安全诊断信息、来源模块与时间。
 * <p>不包含密钥、令牌、授权头、本地绝对路径或其它用户数据。</p>
 */
public record UserError(String code,
                        String message,
                        boolean retryable,
                        Map<String, Object> details,
                        String source,
                        String timestamp) {

    public UserError {
        code = code == null || code.isBlank() ? "UNKNOWN_ERROR" : code;
        message = ErrorSanitizer.sanitizeMessage(message);
        details = ErrorSanitizer.sanitizeDetails(details);
        source = source == null || source.isBlank() ? ErrorCatalog.sourceOf(code) : source;
        timestamp = timestamp == null || timestamp.isBlank() ? Instant.now().toString() : timestamp;
    }

    public static UserError of(String code, String message, boolean retryable, String source,
                               Map<String, Object> details) {
        return new UserError(code, message, retryable, details, source, Instant.now().toString());
    }

    /** 按错误目录生成：已知码使用统一中文文案与 retryable，未知码使用脱敏后的 fallback 并保守不可重试 */
    public static UserError fromCode(String code, String fallbackMessage) {
        return fromCode(code, fallbackMessage, null, null);
    }

    public static UserError fromCode(String code, String fallbackMessage, String source,
                                     Map<String, Object> details) {
        String resolvedCode = code == null || code.isBlank() ? "UNKNOWN_ERROR" : code;
        ErrorCatalog.Definition definition = ErrorCatalog.lookup(resolvedCode);
        String message = definition.known()
                ? definition.message()
                : ErrorSanitizer.sanitizeMessage(
                        fallbackMessage == null || fallbackMessage.isBlank() ? "操作失败，请稍后重试" : fallbackMessage);
        boolean retryable = definition.retryable();
        Map<String, Object> actualDetails = new LinkedHashMap<>();
        if (details != null) {
            actualDetails.putAll(details);
        }
        if (!definition.known() && fallbackMessage != null && !fallbackMessage.isBlank()) {
            actualDetails.put("detail", ErrorSanitizer.sanitizeMessage(fallbackMessage));
        }
        return new UserError(resolvedCode, message, retryable,
                actualDetails, source == null || source.isBlank() ? definition.source() : source,
                Instant.now().toString());
    }

    public UserError withTimestamp(Instant value) {
        return new UserError(code, message, retryable, details, source,
                value == null ? null : value.toString());
    }
}
