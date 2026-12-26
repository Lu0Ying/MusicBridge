package com.musicbridge.library;

import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.web.InvalidRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 曲库读取服务：分页边界、空库、外部标识补充、单条详情与 userId 隔离传递。
 */
class LibraryServiceTest {

    private static final String RECORDING_ID = "22222222-2222-4222-8222-222222222222";

    private LibraryRepository repository;
    private LibraryService service;

    @BeforeEach
    void setUp() {
        repository = mock(LibraryRepository.class);
        service = new LibraryService(repository);
    }

    @Test
    void emptyLibraryReturnsEmptyPageWithoutQueryingRows() {
        when(repository.count("user-a")).thenReturn(0L);

        LibraryPage page = service.page("user-a", 0, 20);

        assertEquals(List.of(), page.items());
        assertEquals(0, page.totalElements());
        assertEquals(0, page.totalPages());
        verify(repository, never()).findPage(org.mockito.ArgumentMatchers.anyString(), anyInt(), anyInt());
    }

    @Test
    void pageMapsRowsAndExternalIds() {
        LibraryRecordingRow row = row("rec-1");
        when(repository.count("user-a")).thenReturn(1L);
        when(repository.findPage("user-a", 0, 20)).thenReturn(List.of(row));
        when(repository.findExternalIds(List.of("rec-1")))
                .thenReturn(Map.of("rec-1", Map.of("MBID", "mb-1")));

        LibraryPage page = service.page("user-a", 0, 20);

        assertEquals(1, page.items().size());
        assertEquals(1, page.totalElements());
        assertEquals(1, page.totalPages());
        assertEquals("rec-1", page.items().get(0).row().recordingId());
        assertEquals(Map.of("MBID", "mb-1"), page.items().get(0).externalIds());
    }

    @Test
    void offsetIsComputedFromPageAndSize() {
        when(repository.count("user-a")).thenReturn(41L);
        when(repository.findPage("user-a", 40, 20)).thenReturn(List.of());
        when(repository.findExternalIds(List.of())).thenReturn(Map.of());

        LibraryPage page = service.page("user-a", 2, 20);

        assertEquals(2, page.page());
        assertEquals(41, page.totalElements());
        assertEquals(3, page.totalPages());
        verify(repository).findPage("user-a", 40, 20);
    }

    @Test
    void defaultsToPageZeroAndSizeTwenty() {
        when(repository.count("user-a")).thenReturn(0L);

        LibraryPage page = service.page("user-a", null, null);

        assertEquals(0, page.page());
        assertEquals(20, page.size());
    }

    @Test
    void rejectsInvalidPagination() {
        assertThrows(InvalidRequestException.class, () -> service.page("user-a", -1, 20));
        assertThrows(InvalidRequestException.class, () -> service.page("user-a", 0, 0));
        assertThrows(InvalidRequestException.class, () -> service.page("user-a", 0, 101));
    }

    @Test
    void acceptsMaximumPageSize() {
        when(repository.count("user-a")).thenReturn(0L);

        LibraryPage page = service.page("user-a", 0, 100);

        assertEquals(100, page.size());
    }

    @Test
    void userIdFromParameterIsTheOnlyIsolationKey() {
        when(repository.count("user-b")).thenReturn(0L);

        service.page("user-b", 0, 20);

        verify(repository).count("user-b");
        verify(repository, never()).count("user-a");
    }

    @Test
    void rowWithoutReleaseKeepsNullableLayers() {
        LibraryRecordingRow row = row("rec-1");
        assertNull(row.releaseTrackId());
        assertNull(row.releaseId());
        assertTrue(row.artists().contains("周杰伦"));
    }

    @Test
    void detailReturnsRowWithExternalIds() {
        LibraryRecordingRow row = row(RECORDING_ID);
        when(repository.findDetail("user-a", RECORDING_ID)).thenReturn(Optional.of(row));
        when(repository.findExternalIds(List.of(RECORDING_ID)))
                .thenReturn(Map.of(RECORDING_ID, Map.of("ISRC", "isrc-1")));

        LibraryEntry entry = service.detail("user-a", RECORDING_ID);

        assertEquals(RECORDING_ID, entry.row().recordingId());
        assertEquals(Map.of("ISRC", "isrc-1"), entry.externalIds());
        assertNull(entry.row().releaseId());
    }

    @Test
    void detailMissingOrOtherUsersRecordingIs404() {
        when(repository.findDetail("user-b", RECORDING_ID)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> service.detail("user-b", RECORDING_ID));
        verify(repository).findDetail("user-b", RECORDING_ID);
    }

    @Test
    void detailRejectsMalformedRecordingIdBeforeQuery() {
        assertThrows(InvalidRequestException.class, () -> service.detail("user-a", "rec-1"));
        assertThrows(InvalidRequestException.class, () -> service.detail("user-a", null));
        verify(repository, never()).findDetail(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void updateFavoriteUpdatesExistingLibraryEntry() {
        when(repository.updateFavorite("user-a", RECORDING_ID, true)).thenReturn(true);

        assertTrue(service.updateFavorite("user-a", RECORDING_ID, true));
        verify(repository).updateFavorite("user-a", RECORDING_ID, true);
    }

    @Test
    void updateFavoriteMissingOrOtherUserIs404() {
        when(repository.updateFavorite("user-b", RECORDING_ID, false)).thenReturn(false);

        assertThrows(ResourceNotFoundException.class,
                () -> service.updateFavorite("user-b", RECORDING_ID, false));
    }

    @Test
    void updateFavoriteRejectsMalformedId() {
        assertThrows(InvalidRequestException.class, () -> service.updateFavorite("user-a", "rec-1", true));
        verify(repository, never()).updateFavorite(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void removeDeletesOwnedLibraryEntryOnly() {
        when(repository.remove("user-a", RECORDING_ID)).thenReturn(true);

        service.remove("user-a", RECORDING_ID);

        verify(repository).remove("user-a", RECORDING_ID);
        verify(repository, never()).remove("user-b", RECORDING_ID);
    }

    @Test
    void removeMissingOrOtherUsersRecordingIs404() {
        when(repository.remove("user-b", RECORDING_ID)).thenReturn(false);

        assertThrows(ResourceNotFoundException.class, () -> service.remove("user-b", RECORDING_ID));
    }

    @Test
    void removeRejectsMalformedRecordingIdBeforeQuery() {
        assertThrows(InvalidRequestException.class, () -> service.remove("user-a", "rec-1"));
        assertThrows(InvalidRequestException.class, () -> service.remove("user-a", null));
        verify(repository, never()).remove(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void favoritesPageQueriesOnlyFavorites() {
        LibraryRecordingRow favorite = row(RECORDING_ID);
        when(repository.countFavorites("user-a")).thenReturn(1L);
        when(repository.findFavoritesPage("user-a", 0, 20)).thenReturn(List.of(favorite));
        when(repository.findExternalIds(List.of(RECORDING_ID))).thenReturn(Map.of());

        LibraryPage page = service.favorites("user-a", 0, 20);

        assertEquals(1, page.items().size());
        assertEquals(1, page.totalElements());
        verify(repository).countFavorites("user-a");
        verify(repository).findFavoritesPage("user-a", 0, 20);
        verify(repository, never()).findPage(org.mockito.ArgumentMatchers.anyString(), anyInt(), anyInt());
    }

    private LibraryRecordingRow row(String recordingId) {
        return new LibraryRecordingRow(Instant.parse("2026-12-01T00:00:00Z"), false, "RECOGNITION",
                recordingId, "晴天", List.of("周杰伦"), 269_000, "ORIGINAL",
                "work-1", "晴天", null, true,
                null, null, null, null, null,
                null, null, null, null, null, null, false);
    }
}
