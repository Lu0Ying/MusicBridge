package com.musicbridge.library;

import java.util.List;

/**
 * 曲库分页结果。
 */
public record LibraryPage(List<LibraryEntry> items, int page, int size, long totalElements, int totalPages) {

    public LibraryPage {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
