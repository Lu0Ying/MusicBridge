package com.musicbridge.web.library;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;

/**
 * 曲库响应中的 Release 层；无关联发行时为 null。
 */
@Schema(name = "Release", description = "发行")
public record ReleaseView(
        String releaseId,
        String title,
        @Schema(nullable = true) LocalDate releaseDate,
        @Schema(nullable = true) String country,
        @Schema(nullable = true) String status,
        @Schema(nullable = true) String mediumFormat) {
}
