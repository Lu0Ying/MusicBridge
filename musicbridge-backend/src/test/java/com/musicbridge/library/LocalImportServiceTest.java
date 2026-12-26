package com.musicbridge.library;

import com.musicbridge.catalog.CatalogRecordingRecord;
import com.musicbridge.catalog.CatalogReleaseRecord;
import com.musicbridge.catalog.CatalogReleaseTrackRecord;
import com.musicbridge.catalog.CatalogRepository;
import com.musicbridge.catalog.CatalogWorkRecord;
import com.musicbridge.web.InvalidRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 本地音乐导入曲库：校验元数据、创建本地占位四层结构、写入 user_library（LOCAL_IMPORT），
 * 并确保不接收或保存文件夹路径。
 */
class LocalImportServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-26T08:00:00Z");
    private static final String USER = "local-user";

    private CatalogRepository catalogRepository;
    private LibraryRepository libraryRepository;
    private LocalImportService service;

    @BeforeEach
    void setUp() {
        catalogRepository = mock(CatalogRepository.class);
        libraryRepository = mock(LibraryRepository.class);
        service = new LocalImportService(catalogRepository, libraryRepository,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void createsLocalPlaceholderRecordingReleaseAndLibraryEntry() {
        when(libraryRepository.findDetail(eq(USER), anyString()))
                .thenAnswer(invocation -> Optional.of(row(invocation.getArgument(1))));

        LibraryEntry entry = service.importLocal(USER, new LocalImportCommand(
                " 夜曲 ", List.of("周杰伦", " 周杰伦 ", ""), " 十一月的萧邦 ", 225_000));

        ArgumentCaptor<CatalogWorkRecord> workCaptor = ArgumentCaptor.forClass(CatalogWorkRecord.class);
        verify(catalogRepository).insertWork(workCaptor.capture());
        CatalogWorkRecord work = workCaptor.getValue();
        assertEquals("夜曲", work.title());
        assertTrue(work.localPlaceholder());
        assertEquals("LOCAL", work.sourceProvider());
        assertNull(work.sourceRecordId());
        assertEquals(NOW, work.retrievedAt());

        ArgumentCaptor<CatalogRecordingRecord> recordingCaptor =
                ArgumentCaptor.forClass(CatalogRecordingRecord.class);
        verify(catalogRepository).insertRecording(recordingCaptor.capture());
        CatalogRecordingRecord recording = recordingCaptor.getValue();
        assertEquals(work.id(), recording.workId());
        assertEquals("夜曲", recording.title());
        assertEquals(List.of("周杰伦"), recording.artists());
        assertEquals(225_000, recording.durationMs());
        assertEquals("ORIGINAL", recording.versionType());
        assertEquals("LOCAL", recording.sourceProvider());
        assertTrue(recording.sourceRecordId() != null && !recording.sourceRecordId().isBlank());
        assertEquals(NOW, recording.retrievedAt());

        ArgumentCaptor<CatalogReleaseRecord> releaseCaptor =
                ArgumentCaptor.forClass(CatalogReleaseRecord.class);
        verify(catalogRepository).insertRelease(releaseCaptor.capture());
        CatalogReleaseRecord release = releaseCaptor.getValue();
        assertEquals("十一月的萧邦", release.title());
        assertTrue(release.localPlaceholder());
        assertEquals("LOCAL", release.sourceProvider());
        assertEquals(recording.sourceRecordId(), release.sourceRecordId());

        ArgumentCaptor<CatalogReleaseTrackRecord> trackCaptor =
                ArgumentCaptor.forClass(CatalogReleaseTrackRecord.class);
        verify(catalogRepository).insertReleaseTrack(trackCaptor.capture());
        CatalogReleaseTrackRecord track = trackCaptor.getValue();
        assertEquals(release.id(), track.releaseId());
        assertEquals(recording.id(), track.recordingId());
        assertEquals(1, track.discNumber());
        assertEquals(1, track.trackNumber());
        assertEquals(0, track.position());
        assertEquals(225_000, track.durationMs());

        verify(catalogRepository).addToUserLibrary(eq(USER), eq(recording.id()), eq(NOW),
                eq("LOCAL_IMPORT"));
        assertEquals(recording.id(), entry.row().recordingId());
        assertEquals(Map.of(), entry.externalIds());
    }

    @Test
    void albumIsOptionalAndEmptyArtistsStayEmpty() {
        when(libraryRepository.findDetail(eq(USER), anyString()))
                .thenAnswer(invocation -> Optional.of(rowWithoutRelease(invocation.getArgument(1))));

        LibraryEntry entry = service.importLocal(USER,
                new LocalImportCommand("纯音乐", null, "   ", null));

        ArgumentCaptor<CatalogRecordingRecord> recordingCaptor =
                ArgumentCaptor.forClass(CatalogRecordingRecord.class);
        verify(catalogRepository).insertRecording(recordingCaptor.capture());
        assertEquals(List.of(), recordingCaptor.getValue().artists());
        assertNull(recordingCaptor.getValue().durationMs());
        verify(catalogRepository, never()).insertRelease(any());
        verify(catalogRepository, never()).insertReleaseTrack(any());
        verify(catalogRepository).addToUserLibrary(eq(USER), eq(recordingCaptor.getValue().id()),
                eq(NOW), eq("LOCAL_IMPORT"));
        assertNull(entry.row().releaseId());
    }

    @Test
    void rejectsInvalidMetadataWithoutWriting() {
        assertThrows(InvalidRequestException.class,
                () -> service.importLocal(USER, new LocalImportCommand("  ", List.of(), null, null)));
        assertThrows(InvalidRequestException.class,
                () -> service.importLocal(USER, new LocalImportCommand(null, List.of(), null, null)));
        assertThrows(InvalidRequestException.class,
                () -> service.importLocal(USER, new LocalImportCommand("x".repeat(513), List.of(), null, null)));
        assertThrows(InvalidRequestException.class,
                () -> service.importLocal(USER, new LocalImportCommand("标题", List.of(), "x".repeat(513), null)));
        assertThrows(InvalidRequestException.class,
                () -> service.importLocal(USER, new LocalImportCommand("标题", List.of("x".repeat(201)), null, null)));
        List<String> tooManyArtists = new ArrayList<>();
        for (int index = 0; index < 21; index++) {
            tooManyArtists.add("artist-" + index);
        }
        assertThrows(InvalidRequestException.class,
                () -> service.importLocal(USER, new LocalImportCommand("标题", tooManyArtists, null, null)));
        assertThrows(InvalidRequestException.class,
                () -> service.importLocal(USER, new LocalImportCommand("标题", List.of(), null, -1)));
        assertThrows(InvalidRequestException.class,
                () -> service.importLocal(USER, new LocalImportCommand("标题\n注入", List.of(), null, null)));
        assertThrows(InvalidRequestException.class,
                () -> service.importLocal(" ", new LocalImportCommand("标题", List.of(), null, null)));
        verifyNoInteractions(catalogRepository);
        verifyNoInteractions(libraryRepository);
    }

    private static LibraryRecordingRow rowWithoutRelease(String recordingId) {
        return new LibraryRecordingRow(NOW, false, "LOCAL_IMPORT", recordingId, "纯音乐",
                List.of(), null, "ORIGINAL", "work-import", "纯音乐", null, true,
                null, null, null, null, null, null, null, null, null, null, null, false);
    }

    private static LibraryRecordingRow row(String recordingId) {
        return new LibraryRecordingRow(NOW, false, "LOCAL_IMPORT", recordingId, "夜曲",
                List.of("周杰伦"), 225_000, "ORIGINAL", "work-import", "夜曲", null, true,
                "track-import", 1, 1, 0, 225_000, "release-import", "十一月的萧邦",
                LocalDate.parse("2005-11-01"), null, null, null, true);
    }
}
