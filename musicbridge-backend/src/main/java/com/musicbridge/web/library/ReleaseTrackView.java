package com.musicbridge.web.library;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 曲库响应中的 ReleaseTrack 层；Recording 未关联发行时为 null。
 */
@Schema(name = "ReleaseTrack", description = "发行中的曲目位置")
public record ReleaseTrackView(
        String releaseTrackId,
        int discNumber,
        int trackNumber,
        int position,
        @Schema(nullable = true) Integer durationMs) {
}
