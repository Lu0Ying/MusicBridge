package com.musicbridge.download;

import org.springframework.dao.DuplicateKeyException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 测试用内存下载任务仓储：模拟带前置状态条件的原子状态转换与 active 唯一约束。
 */
final class InMemoryDownloadTaskRepository implements DownloadTaskRepository {

    private final Map<String, DownloadTaskRecord> tasks = new LinkedHashMap<>();

    @Override
    public synchronized void insert(DownloadTaskRecord task) {
        boolean activeDuplicate = tasks.values().stream().anyMatch(existing ->
                existing.userId().equals(task.userId())
                        && existing.recordingId().equals(task.recordingId())
                        && existing.providerId().equals(task.providerId())
                        && existing.sourceKey().equals(task.sourceKey())
                        && !existing.status().terminal());
        if (activeDuplicate) {
            throw new DuplicateKeyException("duplicate active download task");
        }
        tasks.put(task.id(), task);
    }

    @Override
    public synchronized Optional<DownloadTaskRecord> findByIdAndUserId(String taskId, String userId) {
        DownloadTaskRecord task = tasks.get(taskId);
        return task != null && task.userId().equals(userId) ? Optional.of(task) : Optional.empty();
    }

    @Override
    public synchronized Optional<DownloadTaskRecord> findActive(String userId, String recordingId,
                                                                 String providerId, String sourceKey) {
        return tasks.values().stream()
                .filter(task -> task.userId().equals(userId)
                        && task.recordingId().equals(recordingId)
                        && task.providerId().equals(providerId)
                        && task.sourceKey().equals(sourceKey)
                        && !task.status().terminal())
                .findFirst();
    }

    @Override
    public synchronized List<DownloadTaskRecord> findPage(String userId, int offset, int limit) {
        List<DownloadTaskRecord> ordered = tasks.values().stream()
                .filter(task -> task.userId().equals(userId))
                .sorted(Comparator.comparing(DownloadTaskRecord::createdAt).reversed()
                        .thenComparing(DownloadTaskRecord::id))
                .toList();
        if (offset >= ordered.size()) {
            return List.of();
        }
        return ordered.subList(offset, Math.min(ordered.size(), offset + limit));
    }

    @Override
    public synchronized long count(String userId) {
        return tasks.values().stream().filter(task -> task.userId().equals(userId)).count();
    }

    @Override
    public synchronized boolean markRunning(String taskId, String userId, Instant startedAt) {
        DownloadTaskRecord task = tasks.get(taskId);
        if (task == null || !task.userId().equals(userId) || task.status() != DownloadTaskStatus.READY) {
            return false;
        }
        tasks.put(taskId, copy(task, DownloadTaskStatus.RUNNING, task.bytesDownloaded(), task.totalBytes(),
                task.errorCode(), task.errorMessage(), startedAt, task.finishedAt()));
        return true;
    }

    @Override
    public synchronized int updateProgress(String taskId, long bytesDownloaded, Long totalBytes) {
        DownloadTaskRecord task = tasks.get(taskId);
        if (task == null || task.status() != DownloadTaskStatus.RUNNING) {
            return 0;
        }
        tasks.put(taskId, copy(task, task.status(), bytesDownloaded,
                totalBytes == null ? task.totalBytes() : totalBytes,
                task.errorCode(), task.errorMessage(), task.startedAt(), task.finishedAt()));
        return 1;
    }

    @Override
    public synchronized boolean markCompleted(String taskId, long bytesDownloaded, Long totalBytes,
                                               Instant finishedAt) {
        DownloadTaskRecord task = tasks.get(taskId);
        if (task == null || task.status() != DownloadTaskStatus.RUNNING) {
            return false;
        }
        tasks.put(taskId, copy(task, DownloadTaskStatus.COMPLETED, bytesDownloaded,
                totalBytes == null ? task.totalBytes() : totalBytes,
                null, null, task.startedAt(), finishedAt));
        return true;
    }

    @Override
    public synchronized boolean markFailed(String taskId, String errorCode, String errorMessage,
                                           Instant finishedAt) {
        DownloadTaskRecord task = tasks.get(taskId);
        if (task == null || task.status().terminal()) {
            return false;
        }
        tasks.put(taskId, copy(task, DownloadTaskStatus.FAILED, task.bytesDownloaded(), task.totalBytes(),
                errorCode, errorMessage, task.startedAt(), finishedAt));
        return true;
    }

    @Override
    public synchronized boolean markCancelled(String taskId, Instant finishedAt) {
        DownloadTaskRecord task = tasks.get(taskId);
        if (task == null || task.status().terminal()) {
            return false;
        }
        tasks.put(taskId, copy(task, DownloadTaskStatus.CANCELLED, task.bytesDownloaded(),
                task.totalBytes(), task.errorCode(), task.errorMessage(), task.startedAt(), finishedAt));
        return true;
    }

    @Override
    public synchronized boolean markLocalFailed(String taskId, String errorCode, String errorMessage,
                                                Instant finishedAt) {
        DownloadTaskRecord task = tasks.get(taskId);
        if (task == null || task.status() == DownloadTaskStatus.CANCELLED) {
            return false;
        }
        tasks.put(taskId, copy(task, DownloadTaskStatus.FAILED, task.bytesDownloaded(), task.totalBytes(),
                errorCode, errorMessage, task.startedAt(), finishedAt));
        return true;
    }

    @Override
    public synchronized int markInterrupted(Instant finishedAt) {
        int count = 0;
        for (DownloadTaskRecord task : new ArrayList<>(tasks.values())) {
            if (!task.status().terminal()) {
                tasks.put(task.id(), copy(task, DownloadTaskStatus.FAILED, task.bytesDownloaded(),
                        task.totalBytes(), "INTERRUPTED", "进程重启时下载被中断", task.startedAt(), finishedAt));
                count++;
            }
        }
        return count;
    }

    synchronized DownloadTaskRecord latest(String taskId) {
        return tasks.get(taskId);
    }

    private static DownloadTaskRecord copy(DownloadTaskRecord task, DownloadTaskStatus status,
                                           long bytes, Long total, String errorCode, String errorMessage,
                                           Instant startedAt, Instant finishedAt) {
        return new DownloadTaskRecord(task.id(), task.userId(), task.recordingId(), task.providerId(),
                task.sourceId(), task.sourceKey(), task.fileName(), task.format(), task.mimeType(),
                task.expectedSizeBytes(), bytes, total, task.license(), task.licenseUrl(), task.pageUrl(),
                status, errorCode, errorMessage, task.createdAt(), startedAt, finishedAt);
    }
}
