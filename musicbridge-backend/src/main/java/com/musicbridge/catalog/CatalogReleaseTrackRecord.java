package com.musicbridge.catalog;

/**
 * 待写入的 ReleaseTrack 记录：一条 Recording 在某个 Release 中的位置。
 */
public record CatalogReleaseTrackRecord(
        String id,
        String releaseId,
        String recordingId,
        int discNumber,
        int trackNumber,
        int position,
        Integer durationMs) {
}
