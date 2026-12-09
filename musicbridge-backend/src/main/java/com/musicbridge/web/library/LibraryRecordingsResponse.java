package com.musicbridge.web.library;

import com.musicbridge.library.LibraryPage;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * `GET /api/v1/library/recordings` 响应。
 */
@Schema(name = "LibraryRecordingsResponse", description = "用户曲库分页")
public record LibraryRecordingsResponse(
        List<LibraryRecordingItem> items,
        int page,
        int size,
        long totalElements,
        int totalPages) {

    public static LibraryRecordingsResponse from(LibraryPage libraryPage) {
        return new LibraryRecordingsResponse(
                libraryPage.items().stream().map(LibraryRecordingItem::from).toList(),
                libraryPage.page(), libraryPage.size(),
                libraryPage.totalElements(), libraryPage.totalPages());
    }
}
