package com.musicbridge.playlist;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 歌单与歌单条目仓储；所有读写均校验 playlist.user_id 归属。
 */
public interface PlaylistRepository {

    List<PlaylistRecord> listByUser(String userId);

    Optional<PlaylistRecord> findOwned(String userId, String playlistId);

    void insertPlaylist(String id, String userId, String title, Instant now);

    int updateTitle(String userId, String playlistId, String title, Instant now);

    int deletePlaylist(String userId, String playlistId);

    int touchPlaylist(String playlistId, Instant now);

    boolean isInUserLibrary(String userId, String recordingId);

    Optional<PlaylistItemRecord> findItem(String playlistId, String recordingId);

    /** 插入条目；唯一约束冲突返回 false（不抛异常） */
    boolean insertItem(String id, String playlistId, String recordingId, String sortKey, Instant now);

    int deleteItem(String playlistId, String recordingId);

    List<PlaylistItemSongRow> findItems(String userId, String playlistId, int offset, int limit);

    long countItems(String playlistId);
}
