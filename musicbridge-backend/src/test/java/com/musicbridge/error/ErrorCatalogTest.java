package com.musicbridge.error;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M7 统一错误模型：稳定错误码、中文文案、retryable、未知错误回退与敏感信息脱敏。
 */
class ErrorCatalogTest {

    @Test
    void knownCodesHaveChineseMessagesAndExplicitRetrySemantics() {
        assertTrue(ErrorCatalog.isKnown("PROVIDER_CONFIG_ERROR"));
        assertEquals("尚未配置音乐识别服务，请先完成配置（缺少 API Key 或服务地址）。",
                ErrorCatalog.messageOf("PROVIDER_CONFIG_ERROR"));
        assertFalse(ErrorCatalog.retryable("PROVIDER_CONFIG_ERROR"));
        assertFalse(ErrorCatalog.retryable("PROVIDER_QUOTA_EXCEEDED"));
        assertTrue(ErrorCatalog.retryable("PROVIDER_RATE_LIMITED"));
        assertTrue(ErrorCatalog.retryable("TIMEOUT"));
        assertEquals("暂未找到这首歌曲的歌词。", ErrorCatalog.messageOf("NO_LYRICS"));
        assertEquals("当前环境尚未安装对应语言模型，无法完成翻译。",
                ErrorCatalog.messageOf("MODEL_MISSING"));
        assertEquals("当前歌曲没有可用的合法完整音乐下载来源。",
                ErrorCatalog.messageOf("NO_DOWNLOAD_SOURCE"));
        assertEquals("本地音乐文件已不存在，请重新关联文件。",
                ErrorCatalog.messageOf("LOCAL_FILE_NOT_FOUND"));
        assertEquals("AI 歌词草稿生成功能未启用，请先在设置中主动开启。",
                ErrorCatalog.messageOf("AI_FEATURE_DISABLED"));
        assertFalse(ErrorCatalog.retryable("AI_FEATURE_DISABLED"));
        assertTrue(ErrorCatalog.retryable("AI_RATE_LIMITED"));
    }

    @Test
    void unknownCodeFallsBackSafelyAndSanitizesSecretsAndPaths() {
        UserError error = UserError.fromCode("SOME_NEW_CODE",
                "failed with Bearer secret-token api_key=sk-secret at /home/user/private/file",
                "provider", Map.of("hiddenKey", "secret-value", "httpStatus", 500));

        assertEquals("SOME_NEW_CODE", error.code());
        assertFalse(error.message().contains("secret-token"));
        assertFalse(error.message().contains("sk-secret"));
        assertFalse(error.message().contains("/home/user"));
        assertFalse(error.details().containsKey("hiddenKey"));
        assertEquals(500, error.details().get("httpStatus"));
        assertFalse(error.retryable());
        assertNotNull(error.timestamp());
    }

    @Test
    void detailsDropSensitiveKeysAndTruncateLongValues() {
        Map<String, Object> safe = ErrorSanitizer.sanitizeDetails(Map.of(
                "apiKey", "secret-key",
                "authorization", "Bearer abc",
                "filePath", "/tmp/private",
                "providerErrorCode", "MODEL_MISSING",
                "longText", "x".repeat(1000)));
        assertFalse(safe.containsKey("apiKey"));
        assertFalse(safe.containsKey("authorization"));
        assertFalse(safe.containsKey("filePath"));
        assertEquals("MODEL_MISSING", safe.get("providerErrorCode"));
        assertTrue(String.valueOf(safe.get("longText")).length() <= 401);
    }
}
