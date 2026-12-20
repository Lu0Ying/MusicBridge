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

    Map<String, Map<String, String>> findExternalIds(Collection<String> recordingIds);
}
