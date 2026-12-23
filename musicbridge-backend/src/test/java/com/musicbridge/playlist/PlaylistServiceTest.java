package com.musicbridge.playlist;

import com.musicbridge.library.LibraryRecordingRow;
import com.musicbridge.library.LibraryRepository;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.web.InvalidRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 歌单服务：CRUD、归属校验、曲库成员校验、重复添加幂等与歌曲视图。
 */
class PlaylistServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");
    private static final String PLAYLIST_ID = "22222222-2222-4222-8222-222222222222";
    private static final String RECORDING_ID = "11111111-1111-4111-8111-111111111111";

    private PlaylistRepository repository;
    private LibraryRepository libraryRepository;
    private PlaylistService service;

    @BeforeEach
    void setUp() {
        repository = mock(PlaylistRepository.class);
        libraryRepository = mock(LibraryRepository.class);
        service = new PlaylistService(repository, libraryRepository, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void createTrimsTitleAndRejectsBlankOrTooLong() {
        PlaylistRecord created = service.create("user-a", "  通勤  ");

        assertEquals("通勤", created.title());
        assertEquals("user-a", created.userId());
        verify(repository).insertPlaylist(anyString(), eq("user-a"), eq("通勤"), eq(NOW));
        assertThrows(InvalidRequestException.class, () -> service.create("user-a", "   "));
        assertThrows(InvalidRequestException.class, () -> service.create("user-a", "x".repeat(256)));
    }

    @Test
    void renameRejectsOtherUsersPlaylist() {
        when(repository.updateTitle("user-b", PLAYLIST_ID, "新名", NOW)).thenReturn(0);

        assertThrows(ResourceNotFoundException.class,
                () -> service.rename("user-b", PLAYLIST_ID, "新名"));
    }

    @Test
    void deleteRejectsOtherUsersPlaylist() {
        when(repository.deletePlaylist("user-b", PLAYLIST_ID)).thenReturn(0);

        assertThrows(ResourceNotFoundException.class, () -> service.delete("user-b", PLAYLIST_ID));
    }

    @Test
    void addItemRequiresOwnedPlaylistAndLibraryMembership() {
        when(repository.findOwned("user-a", PLAYLIST_ID)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class,
                () -> service.addItem("user-a", PLAYLIST_ID, RECORDING_ID));

        when(repository.findOwned("user-a", PLAYLIST_ID))
                .thenReturn(Optional.of(playlist("user-a")));
        when(repository.isInUserLibrary("user-a", RECORDING_ID)).thenReturn(false);
        assertThrows(ResourceNotFoundException.class,
                () -> service.addItem("user-a", PLAYLIST_ID, RECORDING_ID));
        verify(repository, never()).insertItem(anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void duplicateAddIsIdempotent() {
        when(repository.findOwned("user-a", PLAYLIST_ID))
                .thenReturn(Optional.of(playlist("user-a")));
        when(repository.isInUserLibrary("user-a", RECORDING_ID)).thenReturn(true);
        when(repository.findItem(PLAYLIST_ID, RECORDING_ID))
                .thenReturn(Optional.of(new PlaylistItemRecord("item-1", PLAYLIST_ID, RECORDING_ID, "001", NOW)));

        PlaylistService.AddItemResult result = service.addItem("user-a", PLAYLIST_ID, RECORDING_ID);

        assertFalse(result.added());
        assertEquals("item-1", result.playlistItemId());
        verify(repository, never()).insertItem(anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void newItemGeneratesSortKeyAndTouchesPlaylist() {
        when(repository.findOwned("user-a", PLAYLIST_ID))
                .thenReturn(Optional.of(playlist("user-a")));
        when(repository.isInUserLibrary("user-a", RECORDING_ID)).thenReturn(true);
        when(repository.findItem(PLAYLIST_ID, RECORDING_ID)).thenReturn(Optional.empty());
        when(repository.insertItem(anyString(), eq(PLAYLIST_ID), eq(RECORDING_ID), anyString(), eq(NOW)))
                .thenReturn(true);

        PlaylistService.AddItemResult result = service.addItem("user-a", PLAYLIST_ID, RECORDING_ID);

        assertTrue(result.added());
        verify(repository).touchPlaylist(PLAYLIST_ID, NOW);
    }

    @Test
    void removeItemIsIdempotentForOwnedPlaylist() {
        when(repository.findOwned("user-a", PLAYLIST_ID))
                .thenReturn(Optional.of(playlist("user-a")));

        service.removeItem("user-a", PLAYLIST_ID, RECORDING_ID);

        verify(repository).deleteItem(PLAYLIST_ID, RECORDING_ID);
        verify(repository).touchPlaylist(PLAYLIST_ID, NOW);
    }

    @Test
    void itemsPageMapsFourLayerAndExternalIds() {
        when(repository.findOwned("user-a", PLAYLIST_ID))
                .thenReturn(Optional.of(playlist("user-a")));
        when(repository.countItems(PLAYLIST_ID)).thenReturn(1L);
        PlaylistItemSongRow row = new PlaylistItemSongRow("item-1", NOW, "001", libraryRow());
        when(repository.findItems("user-a", PLAYLIST_ID, 0, 50)).thenReturn(List.of(row));
        when(libraryRepository.findExternalIds(List.of(RECORDING_ID)))
                .thenReturn(Map.of(RECORDING_ID, Map.of("ISRC", "isrc-1")));

        PlaylistItemsPage page = service.items("user-a", PLAYLIST_ID, 0, 50);

        assertEquals(1, page.items().size());
        assertEquals("item-1", page.items().get(0).playlistItemId());
        assertEquals("001", page.items().get(0).sortKey());
        assertEquals(Map.of("ISRC", "isrc-1"), page.items().get(0).entry().externalIds());
        verify(repository, never()).findItems(eq("user-b"), anyString(), anyInt(), anyInt());
    }

    @Test
    void malformedIdsAndPaginationAreRejected() {
        assertThrows(InvalidRequestException.class, () -> service.items("user-a", "bad", 0, 20));
        assertThrows(InvalidRequestException.class, () -> service.items("user-a", PLAYLIST_ID, -1, 20));
        assertThrows(InvalidRequestException.class, () -> service.items("user-a", PLAYLIST_ID, 0, 101));
        assertThrows(InvalidRequestException.class, () -> service.addItem("user-a", PLAYLIST_ID, "bad"));
    }

    private PlaylistRecord playlist(String userId) {
        return new PlaylistRecord(PLAYLIST_ID, userId, "通勤", NOW, NOW, 0);
    }

    private LibraryRecordingRow libraryRow() {
        return new LibraryRecordingRow(NOW, false, "RECOGNITION", RECORDING_ID, "晴天",
                List.of("周杰伦"), 269_000, "ORIGINAL", "work-1", "晴天", null, true,
                null, null, null, null, null, null, null, null, null, null, null, false);
    }
}
