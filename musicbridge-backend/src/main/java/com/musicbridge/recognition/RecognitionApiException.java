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

    /** 未配置识别服务（例如缺少 AudD Token）或静态配置不完整 */
    public static RecognitionApiException providerConfigError() {
        return new RecognitionApiException(HttpStatus.SERVICE_UNAVAILABLE, "PROVIDER_CONFIG_ERROR",
                "尚未配置音乐识别服务，请先完成配置（缺少 API Key 或服务地址）", false);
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

    /**
     * 补全阶段没有可用元数据 Provider，或全部上游失败。
     * <p>与 {@code UNMATCHED} 语义严格区分：前者是"没能问到"，后者是"问到了但确认不是同一首"。
     * 因此这里必须是 503 + 可重试，而不是 200 + 未匹配。</p>
     */
    public static RecognitionApiException metadataUnavailable() {
        return new RecognitionApiException(HttpStatus.SERVICE_UNAVAILABLE, "METADATA_UNAVAILABLE",
                "当前无可用元数据来源，补全暂不可用", true);
    }

    /** 任务尚未成功完成，没有可补全的候选 */
    public static RecognitionApiException taskNotSucceeded() {
        return new RecognitionApiException(HttpStatus.CONFLICT, "TASK_NOT_SUCCEEDED",
                "识别任务尚未成功完成", false);
    }

    /** 同一候选在 30 秒内重复请求且上游刚刚失败过 */
    public static RecognitionApiException rateLimited(String message) {
        return new RecognitionApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", message, true);
    }

    /** 封面：所有来源都没有封面 */
    public static RecognitionApiException coverNotFound() {
        return new RecognitionApiException(HttpStatus.NOT_FOUND, "COVER_NOT_FOUND",
                "该候选没有可用封面", false);
    }

    /** 封面：来源存在但取图失败（非 2xx / 非图片 / 超限 / 超时） */
    public static RecognitionApiException coverUpstreamFailed(String message) {
        return new RecognitionApiException(HttpStatus.BAD_GATEWAY, "COVER_UPSTREAM_FAILED", message, true);
    }

    /** 试听：该候选没有可用试听（正常业务结果之外的显式不可用） */
    public static RecognitionApiException previewNotAvailable(String message) {
        return new RecognitionApiException(HttpStatus.CONFLICT, "PREVIEW_NOT_AVAILABLE", message, false);
    }

    /** 试听描述符已过期，需要重新获取 */
    public static RecognitionApiException previewExpired() {
        return new RecognitionApiException(HttpStatus.GONE, "PREVIEW_EXPIRED",
                "试听引用已过期，请重新获取", false);
    }

    /** 同一用户已有进行中的试听流 */
    public static RecognitionApiException previewBusy() {
        return new RecognitionApiException(HttpStatus.TOO_MANY_REQUESTS, "PREVIEW_BUSY",
                "已有试听流在进行中", true);
    }

    /** 试听流上游返回非预期状态 */
    public static RecognitionApiException previewUpstreamFailed(String message) {
        return new RecognitionApiException(HttpStatus.BAD_GATEWAY, "PREVIEW_UPSTREAM_FAILED", message, true);
    }

    /** 试听流上游超时 */
    public static RecognitionApiException previewTimeout() {
        return new RecognitionApiException(HttpStatus.GATEWAY_TIMEOUT, "PREVIEW_TIMEOUT",
                "试听上游响应超时", true);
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
