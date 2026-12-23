package com.musicbridge.provider.lrclib;

/**
 * LRCLIB 返回的单条歌词记录（仅保留 M4 需要的字段）。
 */
public record LrclibLyrics(String id,
                           String trackName,
                           String artistName,
                           String albumName,
                           Integer durationSeconds,
                           String plainLyrics,
                           String syncedLyrics,
                           boolean instrumental) {

    public boolean hasLyrics() {
        return !instrumental
                && ((plainLyrics != null && !plainLyrics.isBlank())
                || (syncedLyrics != null && !syncedLyrics.isBlank()));
    }
}
