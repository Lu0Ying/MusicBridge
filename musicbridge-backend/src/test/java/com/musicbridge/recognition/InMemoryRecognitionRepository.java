package com.musicbridge.recognition;

import org.springframework.dao.DuplicateKeyException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 识曲仓储的内存实现，供服务层与 Worker 单元测试使用。
 * <p>只模拟唯一活跃键与状态迁移语义，不覆盖 SQL 细节（由 MySqlMigrationTest 覆盖）。</p>
 */
class InMemoryRecognitionRepository implements RecognitionRepository {

    final Map<String, RecognitionTaskRecord> tasks = new LinkedHashMap<>();
    final Map<String, List<RecognitionCandidateRecord>> candidates = new LinkedHashMap<>();

    @Override
    public synchronized void insertTask(RecognitionTaskRecord task) {
        boolean activeExists = tasks.values().stream()
                .anyMatch(existing -> existing.userId().equals(task.userId())
                        && existing.dedupeKey().equals(task.dedupeKey())
                        && !existing.status().isTerminal());
        if (activeExists) {
            throw new DuplicateKeyException("duplicate active recognition task");
        }
        tasks.put(task.id(), task);
    }

    @Override
    public synchronized Optional<RecognitionTaskRecord> findById(String id) {
        return Optional.ofNullable(tasks.get(id));
    }

    @Override
    public synchronized Optional<RecognitionTaskRecord> findByIdAndUserId(String id, String userId) {
        return findById(id).filter(task -> task.userId().equals(userId));
    }

    @Override
    public synchronized Optional<RecognitionTaskRecord> findActive(String userId, String dedupeKey) {
        return tasks.values().stream()
                .filter(task -> task.userId().equals(userId) && task.dedupeKey().equals(dedupeKey)
                        && !task.status().isTerminal())
                .findFirst();
    }

    @Override
    public synchronized Optional<RecognitionTaskRecord> findLatest(String userId, String dedupeKey) {
        return tasks.values().stream()
                .filter(task -> task.userId().equals(userId) && task.dedupeKey().equals(dedupeKey))
                .max(Comparator.comparing(RecognitionTaskRecord::requestedAt));
    }

    @Override
    public synchronized int countActiveByUserId(String userId) {
        return (int) tasks.values().stream()
                .filter(task -> task.userId().equals(userId) && !task.status().isTerminal())
                .count();
    }

    @Override
    public synchronized boolean markRunning(String id, Instant startedAt) {
        RecognitionTaskRecord task = tasks.get(id);
        if (task == null || task.status() != RecognitionTaskStatus.PENDING) {
            return false;
        }
        tasks.put(id, copy(task, RecognitionTaskStatus.RUNNING, task.providerId(), task.candidateCount(),
                task.errorCode(), task.errorMessage(), task.externalCalls(), task.switches(),
                startedAt, task.finishedAt()));
        return true;
    }

    @Override
    public synchronized boolean markTerminal(String id, RecognitionTaskStatus status, String providerId,
                                             int candidateCount, String errorCode, String errorMessage,
                                             int externalCalls, int switches, Instant finishedAt) {
        RecognitionTaskRecord task = tasks.get(id);
        if (task == null || task.status().isTerminal()) {
            return false;
        }
        tasks.put(id, copy(task, status, providerId, candidateCount, errorCode, errorMessage,
                externalCalls, switches, task.startedAt(), finishedAt));
        return true;
    }

    @Override
    public synchronized void insertCandidates(List<RecognitionCandidateRecord> records) {
        for (RecognitionCandidateRecord record : records) {
            candidates.computeIfAbsent(record.taskId(), key -> new ArrayList<>()).add(record);
        }
    }

    @Override
    public synchronized List<RecognitionCandidateRecord> findCandidates(String taskId) {
        return List.copyOf(candidates.getOrDefault(taskId, List.of()));
    }

    @Override
    public synchronized Optional<RecognitionCandidateRecord> findCandidateForUpdate(String candidateId,
                                                                                    String taskId) {
        return candidates.getOrDefault(taskId, List.of()).stream()
                .filter(candidate -> candidate.id().equals(candidateId))
                .findFirst();
    }

    @Override
    public synchronized void linkCandidateRecording(String candidateId, String recordingId) {
        candidates.values().forEach(list -> list.replaceAll(candidate ->
                candidate.id().equals(candidateId) && candidate.recordingId() == null
                        ? new RecognitionCandidateRecord(candidate.id(), candidate.taskId(), candidate.seq(),
                        candidate.title(), candidate.artists(), candidate.album(), candidate.durationMs(),
                        candidate.candidateReleaseHint(), candidate.confidence(), candidate.externalIds(),
                        recordingId, candidate.createdAt())
                        : candidate));
    }

    @Override
    public synchronized List<RecognitionTaskRecord> findPending() {
        return tasks.values().stream()
                .filter(task -> task.status() == RecognitionTaskStatus.PENDING)
                .toList();
    }

    @Override
    public synchronized int failRunningAfterRestart(Instant now, String errorCode, String errorMessage) {
        int updated = 0;
        for (RecognitionTaskRecord task : List.copyOf(tasks.values())) {
            if (task.status() == RecognitionTaskStatus.RUNNING) {
                tasks.put(task.id(), copy(task, RecognitionTaskStatus.FAILED, task.providerId(),
                        task.candidateCount(), errorCode, errorMessage, task.externalCalls(),
                        task.switches(), task.startedAt(), now));
                updated++;
            }
        }
        return updated;
    }

    @Override
    public synchronized int deleteExpired(Instant now, int limit) {
        List<String> expired = tasks.values().stream()
                .filter(task -> !task.expiresAt().isAfter(now))
                .limit(limit)
                .map(RecognitionTaskRecord::id)
                .toList();
        expired.forEach(id -> {
            tasks.remove(id);
            candidates.remove(id);
        });
        return expired.size();
    }

    private static RecognitionTaskRecord copy(RecognitionTaskRecord task, RecognitionTaskStatus status,
                                              String providerId, int candidateCount, String errorCode,
                                              String errorMessage, int externalCalls, int switches,
                                              Instant startedAt, Instant finishedAt) {
        return new RecognitionTaskRecord(task.id(), task.userId(), task.inputType(), task.clipId(),
                task.consentId(), task.fingerprintSha256(), task.dedupeKey(), task.languageHint(), status,
                providerId, candidateCount, errorCode, errorMessage, externalCalls, switches,
                task.traceId(), task.requestedAt(), startedAt, finishedAt, task.expiresAt());
    }
}
