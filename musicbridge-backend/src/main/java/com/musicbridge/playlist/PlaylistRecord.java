package com.musicbridge.playlist;

import java.time.Instant;

/**
 * 歌单主记录（含条目数量，供列表摘要使用）。
 */
public record PlaylistRecord(String id, String userId, String title, Instant createdAt,
                             Instant updatedAt, int itemCount) {
}
