package com.musicbridge.lyricsdraft;

import java.time.Instant;

/**
 * 对外歌词草稿视图：明确标注 AI_DRAFT 与未确认草稿状态，不混入原始歌词时间轴。
 */
public record LyricsDraftView(String draftId,
                              String recordingId,
                              String type,
                              String status,
                              String content,
                              String targetLanguage,
                              String providerId,
                              String model,
                              String theme,
                              String mood,
                              String style,
                              String structure,
                              Instant createdAt,
                              Instant updatedAt) {

    public static LyricsDraftView from(LyricsDraftRecord record) {
        return new LyricsDraftView(record.id(), record.recordingId(), record.draftType(),
                record.status(), record.content(), record.targetLanguage(), record.providerId(),
                record.model(), record.theme(), record.mood(), record.style(), record.structure(),
                record.createdAt(), record.updatedAt());
    }
}
