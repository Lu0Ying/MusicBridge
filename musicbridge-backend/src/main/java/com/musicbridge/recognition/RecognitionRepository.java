package com.musicbridge.recognition;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 识曲任务与候选仓储。
 * <p>所有按用户查询的方法都以认证上下文中的 userId 为准，跨用户统一视为不存在。</p>
 */
public interface RecognitionRepository {

    void insertTask(RecognitionTaskRecord task);

    Optional<RecognitionTaskRecord> findById(String id);

    Optional<RecognitionTaskRecord> findByIdAndUserId(String id, String userId);

    /** 同一用户同一去重键的活跃任务（PENDING/RUNNING） */
    Optional<RecognitionTaskRecord> findActive(String userId, String dedupeKey);

    /** 同一用户同一去重键的最近一次任务，用于终态复用窗口判断 */
    Optional<RecognitionTaskRecord> findLatest(String userId, String dedupeKey);

    int countActiveByUserId(String userId);

    /** PENDING → RUNNING 条件更新，返回是否由本次调用完成迁移 */
    boolean markRunning(String id, Instant startedAt);

    /** 进入终态并释放活跃标记，返回是否更新成功 */
    boolean markTerminal(String id, RecognitionTaskStatus status, String providerId, int candidateCount,
                         String errorCode, String errorMessage, int externalCalls, int switches,
                         Instant finishedAt);

    void insertCandidates(List<RecognitionCandidateRecord> candidates);

    List<RecognitionCandidateRecord> findCandidates(String taskId);

    /** 确认时锁定候选行，避免并发重复创建 Recording */
    Optional<RecognitionCandidateRecord> findCandidateForUpdate(String candidateId, String taskId);

    /** 候选关联到 Recording；仅在尚未关联时更新，重复调用保持原值 */
    void linkCandidateRecording(String candidateId, String recordingId);

    List<RecognitionTaskRecord> findPending();

    /** 进程重启：所有 RUNNING 任务置 FAILED，避免重复外发与重复计费 */
    int failRunningAfterRestart(Instant now, String errorCode, String errorMessage);

    int deleteExpired(Instant now, int limit);
}
