package com.musicbridge.library;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 曲库只读仓储；所有方法都以认证上下文中的 userId 为准。
 */
public interface LibraryRepository {

    List<LibraryRecordingRow> findPage(String userId, int offset, int limit);

    long count(String userId);

    Map<String, Map<String, String>> findExternalIds(Collection<String> recordingIds);
}
