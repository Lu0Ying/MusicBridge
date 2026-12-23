package com.musicbridge.playlist;

import com.musicbridge.library.LibraryRecordingRow;

import java.time.Instant;

/**
 * 歌单歌曲行：歌单条目元数据 + 复用的曲库四层行数据。
 */
public record PlaylistItemSongRow(String playlistItemId, Instant addedAt, String sortKey,
                                  LibraryRecordingRow libraryRow) {
}
