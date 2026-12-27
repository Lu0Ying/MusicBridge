package com.musicbridge.recognition;

import com.musicbridge.error.ErrorCatalog;
import com.musicbridge.provider.error.ProviderErrorCode;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 校验归一化 Provider 错误码到任务错误码、再到用户提示的映射完整性。
 */
class RecognitionWorkerErrorMappingTest {

    @Test
    void allProviderErrorCodesMapToRegisteredUserFacingMessages() {
        Map<ProviderErrorCode, String> expected = new java.util.HashMap<>();
        expected.put(ProviderErrorCode.NO_MATCH, null);
        expected.put(ProviderErrorCode.TEMPORARY_UNAVAILABLE, "PROVIDER_UNAVAILABLE");
        expected.put(ProviderErrorCode.UNSUPPORTED_INPUT, "INVALID_AUDIO");
        expected.put(ProviderErrorCode.RATE_LIMITED, "PROVIDER_RATE_LIMITED");
        expected.put(ProviderErrorCode.QUOTA_EXCEEDED, "PROVIDER_QUOTA_EXCEEDED");
        expected.put(ProviderErrorCode.AUTH_INVALID, "PROVIDER_AUTH_INVALID");
        expected.put(ProviderErrorCode.PERMISSION_DENIED, "PROVIDER_PERMISSION_DENIED");
        expected.put(ProviderErrorCode.CONFIG_ERROR, "PROVIDER_CONFIG_ERROR");
        expected.put(ProviderErrorCode.UPSTREAM_ERROR, "PROVIDER_ERROR");

        for (Map.Entry<ProviderErrorCode, String> entry : expected.entrySet()) {
            String code = RecognitionWorker.mapTaskErrorCode(entry.getKey());
            assertEquals(entry.getValue(), code, "providerCode=" + entry.getKey());
            if (code != null) {
                assertNotNull(ErrorCatalog.lookup(code), "UI 错误码未注册: " + code);
                assertFalse(ErrorCatalog.lookup(code).message().isBlank(), "UI 文案不能为空: " + code);
            }
        }
        assertTrue(ErrorCatalog.isKnown("PROVIDER_ERROR"));
        assertFalse(ErrorCatalog.retryable("PROVIDER_ERROR"), "AudD 业务错误不应提示用户盲目重试");
        assertFalse(ErrorCatalog.retryable("PROVIDER_AUTH_INVALID"));
        assertFalse(ErrorCatalog.retryable("PROVIDER_QUOTA_EXCEEDED"));
    }
}
