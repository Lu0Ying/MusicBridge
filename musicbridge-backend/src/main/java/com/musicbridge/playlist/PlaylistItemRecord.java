package com.musicbridge.playlist;

import java.time.Instant;

/**
 * 歌单条目主记录。
 */
public record PlaylistItemRecord(String id, String playlistId, String recordingId,
                                 String sortKey, Instant addedAt) {
}
