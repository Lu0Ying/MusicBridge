package com.musicbridge.recognition;

import org.springframework.http.HttpStatus;

/**
 * 识曲同步阶段的业务异常：携带 HTTP 状态与错误码，由全局异常处理统一输出。
 * <p>任务执行阶段的失败一律写任务级错误码，不使用本异常。</p>
 */
public class RecognitionApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final boolean retryAfter;

    private RecognitionApiException(HttpStatus status, String code, String message, boolean retryAfter) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryAfter = retryAfter;
    }

    public static RecognitionApiException invalidInput(String message) {
        return new RecognitionApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", message, false);
    }

    public static RecognitionApiException validationFailed(String message) {
        return new RecognitionApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message, false);
    }

    public static RecognitionApiException providerUnavailable() {
        return new RecognitionApiException(HttpStatus.SERVICE_UNAVAILABLE, "PROVIDER_UNAVAILABLE",
                "当前配置无可用识曲 Provider", true);
    }

    public static RecognitionApiException queueFull() {
        return new RecognitionApiException(HttpStatus.TOO_MANY_REQUESTS, "QUEUE_FULL",
                "识别队列已满，请稍后重试", true);
    }

    public static RecognitionApiException tooManyActiveTasks() {
        return new RecognitionApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_ACTIVE_TASKS",
                "进行中的识别任务已达上限", true);
    }

    public static RecognitionApiException serviceUnavailable() {
        return new RecognitionApiException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE",
                "识别子系统正在停机", true);
    }

    public static RecognitionApiException conflict(String message) {
        return new RecognitionApiException(HttpStatus.CONFLICT, "CONFLICT", message, false);
    }

    /**
     * Mock 识别结果禁止入库。
     * <p>任务、候选与请求本身都合法，被拒绝的原因是结果来源不可信，因此不用 400/404/409：
     * 400 会暗示请求有误，404 会掩盖任务真实存在，409 会与“任务状态不是 SUCCEEDED”混淆。
     * 归入 403 与既有 {@code FORBIDDEN}/{@code PERMISSION_DENIED} 同一语义族，
     * 但使用独立错误码，客户端可据此区分“越权”与“结果不可入库”。</p>
     */
    public static RecognitionApiException mockResultNotConfirmable() {
        return new RecognitionApiException(HttpStatus.FORBIDDEN, "MOCK_RESULT_NOT_CONFIRMABLE",
                "Mock 识别结果禁止入库", false);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public boolean retryAfter() {
        return retryAfter;
    }
}
