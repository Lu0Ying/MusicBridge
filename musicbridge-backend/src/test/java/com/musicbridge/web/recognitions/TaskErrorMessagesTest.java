package com.musicbridge.web.recognitions;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 任务级错误码 → 用户可见文案的映射：code 稳定、文案可读、未知码不丢诊断信息。
 */
class TaskErrorMessagesTest {

    private static final Map<String, String> EXPECTED = Map.of(
            "PROVIDER_UNAVAILABLE", "识别服务暂不可用（可能未配置或已禁用），请稍后重试",
            "PROVIDER_AUTH_INVALID", "识别服务鉴权失败，请检查 API Key 配置",
            "PROVIDER_CONFIG_ERROR", "识别服务配置不完整（缺少 API Key 或服务地址），请检查配置",
            "PROVIDER_PERMISSION_DENIED", "识别服务拒绝访问，请检查账号权限或订阅状态",
            "PROVIDER_QUOTA_EXCEEDED", "识别服务额度已用尽，请稍后重试或更换账号",
            "PROVIDER_RATE_LIMITED", "识别请求过于频繁，已被限流，请稍后重试",
            "TIMEOUT", "识别超时，请重试");

    @Test
    void mapsKnownCodesToChineseMessages() {
        EXPECTED.forEach((code, expected) -> {
            String message = TaskErrorMessages.message(code, "原始诊断信息");
            assertEquals(expected, message);
            assertNotEquals(code, message, "文案不能只是错误码本身");
        });
    }

    @Test
    void localBudgetAndRestartCodesAlsoHaveMessages() {
        assertEquals("本次识别已超出调用预算，已停止对外请求",
                TaskErrorMessages.message("BUDGET_EXCEEDED", "fallback"));
        assertEquals("服务重启导致识别中断，请重新提交",
                TaskErrorMessages.message("INTERRUPTED_RESTART", "fallback"));
        assertEquals("音频片段已过期或被清理，请重新导入",
                TaskErrorMessages.message("CLIP_EXPIRED", "fallback"));
        assertEquals("上传授权已失效，请重新授权",
                TaskErrorMessages.message("CONSENT_REVOKED", "fallback"));
    }

    @Test
    void unknownCodeKeepsOriginalDiagnosticMessage() {
        assertEquals("Provider 调用失败: TEMPORARY_UNAVAILABLE",
                TaskErrorMessages.message("PROVIDER_TEMPORARY_UNAVAILABLE",
                        "Provider 调用失败: TEMPORARY_UNAVAILABLE"));
    }

    @Test
    void nullCodeReturnsFallback() {
        assertNull(TaskErrorMessages.message(null, null));
    }
}
