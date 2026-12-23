package com.musicbridge.lyrics;

import com.musicbridge.error.UserError;
import com.musicbridge.provider.lyrics.LyricLineDTO;

import java.util.List;

/**
 * 歌词查询结果：命中/无歌词/上游不可用均通过 available + reason 表达。
 */
public record LyricsAvailability(boolean available,
                                 String recordingId,
                                 String lyricsId,
                                 String source,
                                 String sourceRecordId,
                                 String language,
                                 String plainText,
                                 boolean synced,
                                 List<LyricLineDTO> lines,
                                 String reason,
                                 String detail,
                                 Integer retryAfterSeconds,
                                 UserError error,
                                 boolean persisted,
                                 UserError persistenceError) {

    public LyricsAvailability {
        lines = lines == null ? List.of() : List.copyOf(lines);
    }

    public static LyricsAvailability available(String recordingId, String lyricsId, String source,
                                               String sourceRecordId, String language,
                                               String plainText, List<LyricLineDTO> lines) {
        List<LyricLineDTO> actualLines = lines == null ? List.of() : List.copyOf(lines);
        return new LyricsAvailability(true, recordingId, lyricsId, source, sourceRecordId, language,
                plainText, !actualLines.isEmpty(), actualLines, null, null, null, null, true, null);
    }

    public static LyricsAvailability availableWithPersistence(String recordingId, String lyricsId, String source,
                                                               String sourceRecordId, String language,
                                                               String plainText, List<LyricLineDTO> lines,
                                                               boolean persisted, UserError persistenceError) {
        List<LyricLineDTO> actualLines = lines == null ? List.of() : List.copyOf(lines);
        return new LyricsAvailability(true, recordingId, lyricsId, source, sourceRecordId, language,
                plainText, !actualLines.isEmpty(), actualLines, null, null, null, null,
                persisted, persistenceError);
    }

    public static LyricsAvailability unavailable(String recordingId, String reason, String detail,
                                                 Integer retryAfterSeconds) {
        return new LyricsAvailability(false, recordingId, null, null, null, null, null, false,
                List.of(), reason, detail, retryAfterSeconds,
                UserError.fromCode(reason, detail, "lyrics", null), false, null);
    }
}
