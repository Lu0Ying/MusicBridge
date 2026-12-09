package com.musicbridge.library;

import java.util.Map;

/**
 * 曲库条目：行数据 + 该 Recording 的外部标识。
 */
public record LibraryEntry(LibraryRecordingRow row, Map<String, String> externalIds) {

    public LibraryEntry {
        externalIds = externalIds == null ? Map.of() : Map.copyOf(externalIds);
    }
}
