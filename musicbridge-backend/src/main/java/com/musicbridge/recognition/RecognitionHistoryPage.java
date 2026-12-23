package com.musicbridge.recognition;

import java.util.List;

/**
 * 识别历史分页结果。
 */
public record RecognitionHistoryPage(List<RecognitionHistoryRecord> items, int page, int size,
                                     long totalElements, int totalPages) {

    public RecognitionHistoryPage {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
