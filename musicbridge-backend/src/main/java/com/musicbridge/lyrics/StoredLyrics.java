package com.musicbridge.lyrics;

import com.musicbridge.provider.lyrics.LyricLineDTO;

import java.time.Instant;
import java.util.List;

/**
 * 已持久化的歌词（原文或翻译/音译变体）。
 * <p>sourceLyricsId 仅翻译/音译使用，指向对应原文 lyrics 行；原文自身为 null。</p>
 */
public record StoredLyrics(String lyricsId,
                           String recordingId,
                           String sourceLyricsId,
                           String language,
                           String providerId,
                           String plainText,
                           List<LyricLineDTO> lines,
                           Instant updatedAt) {

    public StoredLyrics {
        lines = lines == null ? List.of() : List.copyOf(lines);
    }

    public StoredLyrics(String lyricsId, String recordingId, String language, String providerId,
                        String plainText, List<LyricLineDTO> lines, Instant updatedAt) {
        this(lyricsId, recordingId, null, language, providerId, plainText, lines, updatedAt);
    }
}
