package com.musicbridge.web.library;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;

/**
 * 曲库响应中的 Release 层；无关联发行时为 null。
 * <p>{@code isLocalPlaceholder=true} 表示该发行只由本地识别候选的专辑名推导，未经外部权威核实；
 * 显式暴露给客户端，便于区分“本地占位资料”与正式发行。</p>
 */
@Schema(name = "Release", description = "发行")
public record ReleaseView(
        String releaseId,
        String title,
        @Schema(nullable = true) LocalDate releaseDate,
        @Schema(nullable = true) String country,
        @Schema(nullable = true) String status,
        @Schema(nullable = true) String mediumFormat,
        @JsonProperty("isLocalPlaceholder")
        @Schema(description = "是否为本地占位发行（未经外部权威核实）")
        boolean isLocalPlaceholder) {
}
