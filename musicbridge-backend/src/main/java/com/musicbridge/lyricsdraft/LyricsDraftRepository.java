package com.musicbridge.lyricsdraft;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 歌词草稿仓储，所有查询都按 userId 隔离。
 */
public interface LyricsDraftRepository {

    void insert(LyricsDraftRecord draft);

    Optional<LyricsDraftRecord> findByIdAndUserId(String draftId, String userId);

    List<LyricsDraftRecord> findPage(String userId, String recordingId, int offset, int limit);

    long count(String userId, String recordingId);

    boolean updateContent(String draftId, String userId, String content, Instant updatedAt);

    boolean deleteByIdAndUserId(String draftId, String userId);
}
