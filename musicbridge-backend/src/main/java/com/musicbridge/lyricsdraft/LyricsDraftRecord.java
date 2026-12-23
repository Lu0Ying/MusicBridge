package com.musicbridge.lyricsdraft;

import java.time.Instant;

/**
 * AI 原创歌词草稿记录：独立于 M4/M5 lyrics 表，draft_type 恒为 AI_DRAFT。
 */
public record LyricsDraftRecord(String id,
                                String userId,
                                String recordingId,
                                String draftType,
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
}
