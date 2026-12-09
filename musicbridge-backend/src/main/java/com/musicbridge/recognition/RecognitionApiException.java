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
