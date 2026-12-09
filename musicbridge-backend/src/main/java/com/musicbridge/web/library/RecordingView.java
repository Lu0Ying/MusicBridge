package com.musicbridge.web.library;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/**
 * 曲库响应中的 Recording 层。
 */
@Schema(name = "Recording", description = "录音版本")
public record RecordingView(
        String recordingId,
        String title,
        List<String> artists,
        @Schema(nullable = true) Integer durationMs,
        String versionType,
        Map<String, String> externalIds) {
}
