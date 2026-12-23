package com.musicbridge.lyrics;

import com.musicbridge.error.UserError;
import com.musicbridge.provider.lyrics.LyricLineDTO;

import java.util.List;

/**
 * 歌词翻译或音译的统一结果视图。
 * <p>lines 保留原文 lineNo 与时间戳（普通歌词 startMs 为 null），通过 lineNo 与原文逐行关联。</p>
 */
public record LyricsVariantView(boolean available,
                                String recordingId,
                                String kind,
                                String language,
                                String provider,
                                String scheme,
                                String sourceLyricsId,
                                String plainText,
                                boolean synced,
                                List<LyricLineDTO> lines,
                                boolean partial,
                                List<Integer> failedLineNos,
                                String reason,
                                String detail,
                                Integer retryAfterSeconds,
                                boolean cached,
                                UserError error,
                                boolean persisted,
                                UserError persistenceError) {

    public LyricsVariantView {
        lines = lines == null ? List.of() : List.copyOf(lines);
        failedLineNos = failedLineNos == null ? List.of() : List.copyOf(failedLineNos);
    }

    public static LyricsVariantView available(String recordingId, String kind, String language,
                                              String provider, String scheme, String sourceLyricsId,
                                              String plainText, boolean synced, List<LyricLineDTO> lines,
                                              boolean partial, List<Integer> failedLineNos, boolean cached) {
        return new LyricsVariantView(true, recordingId, kind, language, provider, scheme,
                sourceLyricsId, plainText, synced, lines, partial, failedLineNos, null, null, null,
                cached, null, true, null);
    }

    public static LyricsVariantView availableWithPersistence(String recordingId, String kind, String language,
                                                              String provider, String scheme,
                                                              String sourceLyricsId, String plainText,
                                                              boolean synced, List<LyricLineDTO> lines,
                                                              boolean partial, List<Integer> failedLineNos,
                                                              boolean cached, boolean persisted,
                                                              UserError persistenceError) {
        return new LyricsVariantView(true, recordingId, kind, language, provider, scheme,
                sourceLyricsId, plainText, synced, lines, partial, failedLineNos, null, null, null,
                cached, null, persisted, persistenceError);
    }

    public static LyricsVariantView unavailable(String recordingId, String kind, String language,
                                                String provider, String scheme, String reason,
                                                String detail, Integer retryAfterSeconds) {
        return new LyricsVariantView(false, recordingId, kind, language, provider, scheme, null,
                null, false, List.of(), false, List.of(), reason, detail, retryAfterSeconds, false,
                UserError.fromCode(reason, detail, "translation", null), false, null);
    }
}
