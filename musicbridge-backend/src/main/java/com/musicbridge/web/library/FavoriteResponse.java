package com.musicbridge.web.library;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 收藏 / 取消收藏响应：只确认目标曲目与最新收藏标记。
 */
@Schema(name = "FavoriteResponse", description = "收藏状态")
public record FavoriteResponse(String recordingId, boolean favorite) {
}
