package com.musicbridge.recognition;

import com.musicbridge.security.ResourceNotFoundException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 候选级端点的统一校验链（契约 §3.2 顺序）：
 * 路径参数格式 → 任务归属（跨用户按不存在处理）→ 任务终态 → 候选归属 → Mock 结果拦截。
 * <p>先判"任务存不存在"再判"状态对不对"，避免用 409 泄露他人任务的存在性。</p>
 */
@Service
public class CandidateAccessService {

    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final RecognitionRepository repository;
    private final Clock clock;

    public CandidateAccessService(RecognitionRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    public CandidateContext require(String userId, String recognitionId, String candidateId) {
        requireUuid(recognitionId, "recognitionId 格式非法");
        requireUuid(candidateId, "candidateId 格式非法");

        RecognitionTaskRecord task = repository.findByIdAndUserId(recognitionId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("识别任务不存在"));
        Instant now = clock.instant();
        if (!now.isBefore(task.expiresAt())) {
            throw new ResourceNotFoundException("识别任务已过期");
        }
        if (task.status() != RecognitionTaskStatus.SUCCEEDED) {
            throw RecognitionApiException.taskNotSucceeded();
        }
        RecognitionCandidateRecord candidate = findCandidate(task.id(), candidateId);
        rejectMock(task);
        return new CandidateContext(task, candidate);
    }

    private RecognitionCandidateRecord findCandidate(String taskId, String candidateId) {
        List<RecognitionCandidateRecord> candidates = repository.findCandidates(taskId);
        return candidates.stream()
                .filter(record -> record.id().equals(candidateId))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("候选不存在"));
    }

    /**
     * Mock 结果不得进入真实链路（补全/封面/试听）。
     * <p>判定放在服务端而不是靠界面隐藏：curl 一样受限。前缀匹配不区分大小写，避免变体绕过。</p>
     */
    private void rejectMock(RecognitionTaskRecord task) {
        String providerId = task.providerId();
        if (providerId != null && providerId.toLowerCase(java.util.Locale.ROOT).startsWith("mock")) {
            throw RecognitionApiException.mockResultNotConfirmable();
        }
    }

    private static void requireUuid(String value, String message) {
        if (value == null || !UUID_PATTERN.matcher(value).matches()) {
            throw RecognitionApiException.validationFailed(message);
        }
    }
}
