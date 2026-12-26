package com.musicbridge.library;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 曲库只读仓储；所有方法都以认证上下文中的 userId 为准。
 */
public interface LibraryRepository {

    List<LibraryRecordingRow> findPage(String userId, int offset, int limit);

    /** 按用户 + Recording 查单条；不属于该用户时返回空，与“不存在”同一语义 */
    Optional<LibraryRecordingRow> findDetail(String userId, String recordingId);

    long count(String userId);

    List<LibraryRecordingRow> findFavoritesPage(String userId, int offset, int limit);

    long countFavorites(String userId);

    /** 更新收藏标记；返回目标歌曲是否属于当前用户曲库 */
    boolean updateFavorite(String userId, String recordingId, boolean favorite);

    /**
     * 将歌曲移出当前用户曲库，同时清理该用户歌单中的对应条目与网页上下文关联；
     * 不删除曲库目录数据（work/recording/release 等）。返回目标歌曲原先是否属于当前用户曲库。
     */
    boolean remove(String userId, String recordingId);

    Map<String, Map<String, String>> findExternalIds(Collection<String> recordingIds);
}
