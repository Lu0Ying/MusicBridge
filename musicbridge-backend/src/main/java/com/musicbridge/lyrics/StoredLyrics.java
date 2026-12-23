package com.musicbridge.lyrics;

import com.musicbridge.provider.lyrics.LyricLineDTO;

import java.time.Instant;
import java.util.List;

/**
 * 已持久化的原文歌词（lyrics + lyric_line）。
 */
public record StoredLyrics(String lyricsId,
                           String recordingId,
                           String language,
                           String providerId,
                           String plainText,
                           List<LyricLineDTO> lines,
                           Instant updatedAt) {

    public StoredLyrics {
        lines = lines == null ? List.of() : List.copyOf(lines);
    }
}
