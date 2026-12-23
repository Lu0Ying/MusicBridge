package com.musicbridge.web.lyrics;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.musicbridge.error.UserError;
import com.musicbridge.lyrics.LyricsAvailability;
import com.musicbridge.provider.lyrics.LyricLineDTO;

import java.util.List;

/**
 * `GET /api/v1/recordings/{recordingId}/lyrics` 响应。
 * <p>不可用时同样输出全部字段（available=false + reason），便于桌面端统一处理。</p>
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record LyricsResponse(boolean available,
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

    public static LyricsResponse from(LyricsAvailability availability) {
        return new LyricsResponse(availability.available(), availability.recordingId(),
                availability.lyricsId(), availability.source(), availability.sourceRecordId(),
                availability.language(), availability.plainText(), availability.synced(),
                availability.lines(), availability.reason(), availability.detail(),
                availability.retryAfterSeconds(), availability.error(), availability.persisted(),
                availability.persistenceError());
    }
}
