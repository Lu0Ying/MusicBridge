package com.musicbridge.download;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 下载任务仓储：任务持久化与状态转换以带前置状态条件的 SQL 保证并发安全。
 */
public interface DownloadTaskRepository {

    void insert(DownloadTaskRecord task);

    Optional<DownloadTaskRecord> findByIdAndUserId(String taskId, String userId);

    Optional<DownloadTaskRecord> findActive(String userId, String recordingId,
                                            String providerId, String sourceKey);

    List<DownloadTaskRecord> findPage(String userId, int offset, int limit);

    long count(String userId);

    boolean markRunning(String taskId, String userId, Instant startedAt);

    int updateProgress(String taskId, long bytesDownloaded, Long totalBytes);

    boolean markCompleted(String taskId, long bytesDownloaded, Long totalBytes, Instant finishedAt);

    boolean markFailed(String taskId, String errorCode, String errorMessage, Instant finishedAt);

    boolean markCancelled(String taskId, Instant finishedAt);

    boolean markLocalFailed(String taskId, String errorCode, String errorMessage, Instant finishedAt);

    int markInterrupted(Instant finishedAt);
}
