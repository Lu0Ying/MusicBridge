package com.musicbridge.catalog;

import java.time.Instant;
import java.util.List;

/**
 * 待写入的 Recording 记录。`sourceRecordId` 使用本地内部标识（候选 ID），不是第三方 ID。
 */
public record CatalogRecordingRecord(
        String id,
        String workId,
        String title,
        List<String> artists,
        Integer durationMs,
        String versionType,
        String sourceProvider,
        String sourceRecordId,
        Instant retrievedAt) {

    public CatalogRecordingRecord {
        artists = artists == null ? List.of() : List.copyOf(artists);
    }
}
