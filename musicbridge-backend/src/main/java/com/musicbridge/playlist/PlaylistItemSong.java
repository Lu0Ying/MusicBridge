package com.musicbridge.playlist;

import com.musicbridge.library.LibraryEntry;

import java.time.Instant;

/**
 * 歌单歌曲：歌单条目元数据 + 曲库条目（含外部标识）。
 */
public record PlaylistItemSong(String playlistItemId, Instant addedAt, String sortKey, LibraryEntry entry) {
}
