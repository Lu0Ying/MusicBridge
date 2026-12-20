package com.musicbridge.library;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 曲库读取的扁平行：user_library → recording → work，并按关联实际存在 LEFT JOIN release_track/release。
 */
public record LibraryRecordingRow(
        Instant addedAt,
        boolean favorite,
        String source,
        String recordingId,
        String recordingTitle,
        List<String> artists,
        Integer durationMs,
        String versionType,
        String workId,
        String workTitle,
        String workLanguage,
        boolean localPlaceholder,
        String releaseTrackId,
        Integer discNumber,
        Integer trackNumber,
        Integer trackPosition,
        Integer trackDurationMs,
        String releaseId,
        String releaseTitle,
        LocalDate releaseDate,
        String releaseCountry,
        String releaseStatus,
        String mediumFormat,
        boolean releaseLocalPlaceholder) {

    public LibraryRecordingRow {
        artists = artists == null ? List.of() : List.copyOf(artists);
    }
}
