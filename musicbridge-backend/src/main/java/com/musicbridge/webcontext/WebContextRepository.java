package com.musicbridge.webcontext;

import java.util.List;
import java.util.Optional;

/**
 * 网页上下文仓储；所有查询都以 userId 隔离。
 */
public interface WebContextRepository {

    void insert(WebContextRecord record);

    Optional<WebContextRecord> findByClientId(String userId, String clientContextId);

    Optional<WebContextRecord> findByIdAndUserId(String id, String userId);

    long count(String userId, String recordingId);

    List<WebContextRecord> findPage(String userId, String recordingId, int offset, int limit);

    boolean linkRecording(String userId, String id, String recordingId);

    boolean unlinkRecording(String userId, String id);
}
