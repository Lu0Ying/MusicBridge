package com.musicbridge.web.recognitions;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.musicbridge.error.UserError;
import com.musicbridge.preview.PreviewAvailability;

import java.time.Instant;

/**
 * `GET .../preview` 响应（契约 §4.1/4.2）。
 * <p>不可用时同样输出全部字段：{@code available=false}、{@code reason} 非空，
 * 其余业务字段显式 null。全局 {@code non_null} 配置下需要 {@code ALWAYS} 才能保留这些 null。</p>
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record PreviewResponse(boolean available,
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

    public static PreviewResponse from(PreviewAvailability availability) {
        return new PreviewResponse(availability.available(), availability.source(), availability.region(),
                availability.durationSeconds(), availability.mimeType(), availability.streamUrl(),
                availability.expiresAt(), availability.license(), availability.downloadAllowed(),
                availability.reason(), availability.detail(), availability.retryAfterSeconds(),
                availability.error());
    }
}
