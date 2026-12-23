package com.musicbridge.lyricsdraft;

import org.springframework.http.HttpStatus;

import java.util.Map;

/**
 * M7 歌词草稿业务异常：携带 HTTP 状态、稳定错误码与安全诊断信息，由全局异常处理器统一输出。
 */
public class LyricsDraftApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Map<String, Object> details;

    public LyricsDraftApiException(HttpStatus status, String code, String message) {
        this(status, code, message, null);
    }

    public LyricsDraftApiException(HttpStatus status, String code, String message,
                                   Map<String, Object> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details == null ? Map.of() : Map.copyOf(details);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public Map<String, Object> details() {
        return details;
    }
}
