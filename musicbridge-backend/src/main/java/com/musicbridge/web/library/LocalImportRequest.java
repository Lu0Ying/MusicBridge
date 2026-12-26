package com.musicbridge.web.library;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * `POST /api/v1/library/recordings/import` 请求：桌面端从本地音频文件读取到的元数据。
 * <p>不包含本地文件路径、封面二进制或第三方密钥。</p>
 */
@Schema(name = "LocalImportRequest", description = "本地音乐导入曲库的非敏感元数据")
@JsonIgnoreProperties(ignoreUnknown = true)
public record LocalImportRequest(
        @Schema(description = "歌曲标题，必填") String title,
        @Schema(description = "艺人列表，可为空") List<String> artists,
        @Schema(description = "专辑名，可为空", nullable = true) String album,
        @Schema(description = "时长（毫秒），可为空", nullable = true) Integer durationMs) {
}
