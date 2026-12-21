package com.musicbridge.media;

/**
 * 取图失败分类：决定对外是 404 还是 502，以及是否需要重试提示。
 * <p>不区分"哪个 URL 失败"，因为响应里不允许出现第三方地址。</p>
 */
public class CoverFetchException extends RuntimeException {

    public enum Kind {
        /** 上游明确 404：该来源没有这张图 */
        NOT_FOUND,
        /** 上游非 2xx（含 4xx/5xx） */
        UPSTREAM_FAILED,
        /** 建连或读取超时 */
        TIMEOUT,
        /** Content-Type 不在白名单（不是 JPEG/PNG，可能被替换为 HTML 错误页） */
        NOT_IMAGE,
        /** 超过单次 2 MiB 上限 */
        TOO_LARGE
    }

    private final Kind kind;

    public CoverFetchException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public CoverFetchException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
