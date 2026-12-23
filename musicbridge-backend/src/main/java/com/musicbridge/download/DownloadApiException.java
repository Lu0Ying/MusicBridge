package com.musicbridge.download;

import org.springframework.http.HttpStatus;

/**
 * M6 下载业务异常：统一携带 HTTP 状态与业务错误码。
 */
public class DownloadApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public DownloadApiException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static DownloadApiException conflict(String code, String message) {
        return new DownloadApiException(HttpStatus.CONFLICT, code, message);
    }

    public static DownloadApiException forbidden(String code, String message) {
        return new DownloadApiException(HttpStatus.FORBIDDEN, code, message);
    }

    public static DownloadApiException upstream(String code, String message) {
        return new DownloadApiException(HttpStatus.BAD_GATEWAY, code, message);
    }
}
