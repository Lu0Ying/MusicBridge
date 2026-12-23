package com.musicbridge.playlist;

import java.util.List;

/**
 * 歌单歌曲分页结果。
 */
public record PlaylistItemsPage(PlaylistRecord playlist, List<PlaylistItemSong> items,
                                int page, int size, long totalElements, int totalPages) {

    public PlaylistItemsPage {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
