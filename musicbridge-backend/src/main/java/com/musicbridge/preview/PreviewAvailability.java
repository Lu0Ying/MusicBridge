package com.musicbridge.preview;

import com.musicbridge.error.UserError;

import java.time.Instant;

/**
 * 试听查询结果（对外语义层）：所有字段都显式存在，不可用时同理给原因。
 * <p>{@code streamUrl} 只能是本后端相对路径；{@code sourceUrl} 这类第三方地址永远不出现在响应里。</p>
 */
public record PreviewAvailability(boolean available,
                                  String source,
                                  String region,
                                  Integer durationSeconds,
                                  String mimeType,
                                  String streamUrl,
                                  Instant expiresAt,
                                  String license,
                                  boolean downloadAllowed,
                                  String reason,
                                  String detail,
                                  Integer retryAfterSeconds,
                                  UserError error) {

    public static PreviewAvailability streaming(String source, String region, Integer durationSeconds,
                                                String mimeType, String streamUrl, Instant expiresAt) {
        return new PreviewAvailability(true, source, region, durationSeconds, mimeType, streamUrl, expiresAt,
                PreviewCompliance.LICENSE, false, null, null, null, null);
    }

    public static PreviewAvailability unavailable(String reason, String detail, Integer retryAfterSeconds) {
        return unavailableWithError(reason, detail, retryAfterSeconds,
                UserError.fromCode(reason, detail, "preview", null));
    }

    public static PreviewAvailability unavailableWithError(String reason, String detail,
                                                           Integer retryAfterSeconds, UserError error) {
        return new PreviewAvailability(false, null, null, null, null, null, null,
                PreviewCompliance.LICENSE, false, reason, detail, retryAfterSeconds, error);
    }
}
