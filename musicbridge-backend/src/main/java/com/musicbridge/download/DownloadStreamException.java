package com.musicbridge.download;

/**
 * 远程文件流异常：统一错误码供任务失败原因与 HTTP 响应映射。
 */
public class DownloadStreamException extends RuntimeException {

    private final String code;
    private final boolean retryable;

    public DownloadStreamException(String code, String message, boolean retryable, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.retryable = retryable;
    }

    public DownloadStreamException(String code, String message, boolean retryable) {
        this(code, message, retryable, null);
    }

    public String code() {
        return code;
    }

    public boolean retryable() {
        return retryable;
    }
}
