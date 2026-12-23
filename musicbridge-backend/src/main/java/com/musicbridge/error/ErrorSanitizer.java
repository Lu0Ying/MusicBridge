package com.musicbridge.error;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 错误诊断信息脱敏：过滤密钥/令牌字段并截断长文本，避免错误响应与日志泄漏敏感数据。
 */
public final class ErrorSanitizer {

    private static final Pattern BEARER = Pattern.compile("(?i)bearer\\s+[A-Za-z0-9._~+/=-]+");
    private static final Pattern KEY_VALUE = Pattern.compile(
            "(?i)(api[_-]?key|token|authorization|secret|password|client[_-]?id)\\s*[:=]\\s*[^\\s,;]+");
    private static final Pattern UNIX_PATH = Pattern.compile("(?<![A-Za-z0-9])/(?:Users|home|tmp|var|etc|opt|root)/\\S+");
    private static final Pattern WINDOWS_PATH = Pattern.compile("(?i)[A-Z]:\\\\[^\\s]+");
    private static final List<String> SENSITIVE_KEY_PARTS = List.of(
            "key", "token", "secret", "authorization", "password", "cookie", "credential", "path");

    private ErrorSanitizer() {
    }

    public static String sanitizeMessage(String message) {
        if (message == null) {
            return "";
        }
        String value = BEARER.matcher(message).replaceAll("Bearer ***");
        value = KEY_VALUE.matcher(value).replaceAll("$1=***");
        value = UNIX_PATH.matcher(value).replaceAll("<path>");
        value = WINDOWS_PATH.matcher(value).replaceAll("<path>");
        value = value.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim();
        return value.length() > 400 ? value.substring(0, 400) + "…" : value;
    }

    public static Map<String, Object> sanitizeDetails(Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        details.forEach((key, value) -> {
            if (key == null || key.isBlank() || value == null || isSensitiveKey(key)) {
                return;
            }
            Object safe = sanitizeValue(value);
            if (safe != null) {
                result.put(key, safe);
            }
        });
        return result;
    }

    private static boolean isSensitiveKey(String key) {
        String lower = key.toLowerCase();
        return SENSITIVE_KEY_PARTS.stream().anyMatch(lower::contains);
    }

    private static Object sanitizeValue(Object value) {
        if (value instanceof String text) {
            return sanitizeMessage(text);
        }
        if (value instanceof Number || value instanceof Boolean) {
            return value;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> nested = new LinkedHashMap<>();
            map.forEach((key, item) -> {
                if (key != null && !isSensitiveKey(String.valueOf(key))) {
                    Object safe = sanitizeValue(item);
                    if (safe != null) {
                        nested.put(String.valueOf(key), safe);
                    }
                }
            });
            return nested;
        }
        if (value instanceof Iterable<?> iterable) {
            List<Object> list = new java.util.ArrayList<>();
            for (Object item : iterable) {
                if (list.size() >= 20) {
                    break;
                }
                Object safe = sanitizeValue(item);
                if (safe != null) {
                    list.add(safe);
                }
            }
            return list;
        }
        return sanitizeMessage(String.valueOf(value));
    }
}
