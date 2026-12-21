package com.musicbridge.preview;

/**
 * 上游试听取流失败：只区分"超时"与"其它失败"，上层据此映射 504 / 502。
 */
public class PreviewUpstreamException extends RuntimeException {

    public enum Kind {
        TIMEOUT,
        UPSTREAM_FAILED
    }

    private final Kind kind;

    public PreviewUpstreamException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public PreviewUpstreamException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
