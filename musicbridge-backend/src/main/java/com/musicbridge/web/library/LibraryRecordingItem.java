package com.musicbridge.web.library;

import com.musicbridge.library.LibraryEntry;
import com.musicbridge.library.LibraryRecordingRow;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

/**
 * 曲库条目：四层结构中 Release/ReleaseTrack 允许为空。
 */
@Schema(name = "LibraryRecordingItem", description = "用户曲库中的一条 Recording 及其关联")
public record LibraryRecordingItem(
        Instant addedAt,
        boolean favorite,
        @Schema(nullable = true) String source,
        RecordingView recording,
        WorkView work,
        @Schema(nullable = true) ReleaseTrackView releaseTrack,
        @Schema(nullable = true) ReleaseView release) {

    public static LibraryRecordingItem from(LibraryEntry entry) {
        LibraryRecordingRow row = entry.row();
        RecordingView recording = new RecordingView(row.recordingId(), row.recordingTitle(),
                row.artists(), row.durationMs(), row.versionType(), entry.externalIds());
        WorkView work = new WorkView(row.workId(), row.workTitle(), row.workLanguage(),
                row.localPlaceholder());
        ReleaseTrackView releaseTrack = row.releaseTrackId() == null ? null
                : new ReleaseTrackView(row.releaseTrackId(), row.discNumber(), row.trackNumber(),
                row.trackPosition(), row.trackDurationMs());
        ReleaseView release = row.releaseId() == null ? null
                : new ReleaseView(row.releaseId(), row.releaseTitle(), row.releaseDate(),
                row.releaseCountry(), row.releaseStatus(), row.mediumFormat(),
                row.releaseLocalPlaceholder());
        return new LibraryRecordingItem(row.addedAt(), row.favorite(), row.source(),
                recording, work, releaseTrack, release);
    }
}
