package com.musicbridge.web.history;

import com.musicbridge.error.UserError;
import com.musicbridge.recognition.RecognitionHistoryPage;
import com.musicbridge.recognition.RecognitionHistoryRecord;

import java.time.Instant;
import java.util.List;

/**
 * 识别历史分页响应。
 */
public record RecognitionHistoryResponse(List<Item> items, int page, int size,
                                         long totalElements, int totalPages) {

    public static RecognitionHistoryResponse from(RecognitionHistoryPage page) {
        return new RecognitionHistoryResponse(
                page.items().stream().map(Item::from).toList(),
                page.page(), page.size(), page.totalElements(), page.totalPages());
    }

    public record Item(String id,
                       String recognitionId,
                       String status,
                       String title,
                       List<String> artists,
                       String album,
                       String recordingId,
                       String providerId,
                       String errorCode,
                       Instant recognizedAt,
                       UserError error) {

        static Item from(RecognitionHistoryRecord record) {
            UserError error = record.errorCode() == null ? null
                    : UserError.fromCode(record.errorCode(), "识别任务失败", "recognition", null);
            return new Item(record.id(), record.recognitionId(), record.status(), record.title(),
                    record.artists(), record.album(), record.recordingId(), record.providerId(),
                    record.errorCode(), record.recognizedAt(), error);
        }
    }
}
