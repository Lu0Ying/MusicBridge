package com.musicbridge.web.library;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 曲库响应中的 Work 层。
 */
@Schema(name = "Work", description = "作品（本地占位或外部来源）")
public record WorkView(
        String workId,
        String title,
        @Schema(nullable = true) String language,
        boolean localPlaceholder) {
}
