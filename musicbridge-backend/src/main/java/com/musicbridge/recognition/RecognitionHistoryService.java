package com.musicbridge.recognition;

import com.musicbridge.web.InvalidRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * 识别历史服务：记录非 Mock 任务的终态快照，提供按用户分页查询。
 * <p>历史写入失败只告警，不影响识曲任务终态与确认主流程。</p>
 */
@Service
public class RecognitionHistoryService {

    private static final Logger log = LoggerFactory.getLogger(RecognitionHistoryService.class);
    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 100;
    private static final Set<String> LISTED_STATUSES = Set.of("SUCCEEDED", "NO_MATCH", "FAILED");
    private static final Set<String> RECORDED_STATUSES = Set.of("SUCCEEDED", "NO_MATCH", "FAILED");
    private static final String MOCK_PROVIDER_PREFIX = "mock-";

    private final RecognitionHistoryRepository repository;
    private final Clock clock;

    public RecognitionHistoryService(RecognitionHistoryRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /**
     * 记录任务终态。仅记录 SUCCEEDED/NO_MATCH/FAILED 且 Provider 不是 mock-*。
     */
    public void recordTerminal(RecognitionTaskRecord task, RecognitionTaskStatus status,
                               String providerId, String errorCode,
                               RecognitionCandidateRecord topCandidate) {
        if (task == null || status == null || !RECORDED_STATUSES.contains(status.name())) {
            return;
        }
        if (isMockProvider(providerId)) {
            return;
        }
        String title = null;
        List<String> artists = List.of();
        String album = null;
        if (status == RecognitionTaskStatus.SUCCEEDED && topCandidate != null) {
            title = topCandidate.title();
            artists = topCandidate.artists();
            album = topCandidate.album();
        }
        Instant recognizedAt = task.finishedAt() == null ? clock.instant() : task.finishedAt();
        RecognitionHistoryRecord record = new RecognitionHistoryRecord(
                UUID.randomUUID().toString(), task.userId(), task.id(), status.name(), null,
                title, artists, album, providerId, errorCode, recognizedAt);
        try {
            repository.upsert(record);
        } catch (RuntimeException e) {
            log.warn("识别历史写入失败 recognitionId={} status={}", task.id(), status, e);
        }
    }

    /** 确认候选后把历史记录关联到正式 Recording；无对应历史行时无操作 */
    public void linkRecording(String userId, String recognitionId, String recordingId) {
        if (userId == null || recognitionId == null || recordingId == null) {
            return;
        }
        try {
            repository.linkRecording(userId, recognitionId, recordingId);
        } catch (RuntimeException e) {
            log.warn("识别历史关联 Recording 失败 recognitionId={}", recognitionId, e);
        }
    }

    public RecognitionHistoryPage page(String userId, Integer page, Integer size, String status) {
        int resolvedPage = page == null ? 0 : page;
        int resolvedSize = size == null ? DEFAULT_SIZE : size;
        if (resolvedPage < 0) {
            throw new InvalidRequestException("page 不能为负数");
        }
        if (resolvedSize < 1 || resolvedSize > MAX_SIZE) {
            throw new InvalidRequestException("size 必须在 1–100 之间");
        }
        String normalizedStatus = null;
        if (status != null && !status.isBlank()) {
            normalizedStatus = status.trim().toUpperCase(Locale.ROOT);
            if (!LISTED_STATUSES.contains(normalizedStatus)) {
                throw new InvalidRequestException("status 仅支持 SUCCEEDED/NO_MATCH/FAILED");
            }
        }
        long total = repository.count(userId, normalizedStatus);
        int offset = resolvedPage * resolvedSize;
        List<RecognitionHistoryRecord> items = total == 0
                ? List.of()
                : repository.findPage(userId, normalizedStatus, offset, resolvedSize);
        int totalPages = total == 0 ? 0 : (int) ((total + resolvedSize - 1) / resolvedSize);
        return new RecognitionHistoryPage(items, resolvedPage, resolvedSize, total, totalPages);
    }

    private static boolean isMockProvider(String providerId) {
        return providerId != null && providerId.toLowerCase(Locale.ROOT).startsWith(MOCK_PROVIDER_PREFIX);
    }
}
