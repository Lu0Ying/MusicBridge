package com.musicbridge.recognition;

import com.musicbridge.catalog.CatalogRecordingRecord;
import com.musicbridge.catalog.CatalogRepository;
import com.musicbridge.catalog.CatalogWorkRecord;
import com.musicbridge.catalog.ExternalRefRecord;
import com.musicbridge.security.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 确认候选并落库：Work 占位 + Recording + external_ref + 可选 user_library。
 * <p>候选已关联 Recording 时直接复用；重复调用通过候选 `recording_id` 与事件 `dedupe_key` 保持幂等。</p>
 */
@Service
public class RecognitionConfirmService {

    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Set<String> ALLOWED_ID_TYPES = Set.of(
            "ISRC", "MBID", "SPOTIFY_ID", "ITUNES_ID", "ACOUSTID");
    private static final int MAX_ID_VALUE_LENGTH = 64;
    private static final String LOCAL_SOURCE = "LOCAL";
    private static final String LIBRARY_SOURCE = "RECOGNITION";
    private static final String DEFAULT_VERSION_TYPE = "ORIGINAL";
    /** Mock Provider 的 id 前缀：与桌面端 recognition-policy 的判定保持一致 */
    private static final String MOCK_PROVIDER_PREFIX = "mock-";

    private final RecognitionRepository recognitionRepository;
    private final CatalogRepository catalogRepository;
    private final MusicEventWriter eventWriter;
    private final Clock clock;

    public RecognitionConfirmService(RecognitionRepository recognitionRepository,
                                     CatalogRepository catalogRepository,
                                     MusicEventWriter eventWriter,
                                     Clock clock) {
        this.recognitionRepository = recognitionRepository;
        this.catalogRepository = catalogRepository;
        this.eventWriter = eventWriter;
        this.clock = clock;
    }

    @Transactional
    public RecognitionConfirmResult confirm(String userId, String recognitionId,
                                            RecognitionConfirmCommand command) {
        String taskId = requireUuid(recognitionId, "recognitionId 格式非法");
        if (command == null) {
            throw RecognitionApiException.validationFailed("请求体不能为空");
        }
        String candidateId = requireUuid(command.candidateId(), "candidateId 格式非法");
        Instant now = clock.instant();

        RecognitionTaskRecord task = recognitionRepository.findByIdAndUserId(taskId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("识别任务不存在"));
        if (!now.isBefore(task.expiresAt())) {
            throw new ResourceNotFoundException("识别任务已过期");
        }
        if (task.status() != RecognitionTaskStatus.SUCCEEDED) {
            throw RecognitionApiException.conflict("任务不是 SUCCEEDED，无法确认候选");
        }
        // Mock 结果只用于开发/演示，禁止写入正式曲库。
        // 校验放在所有写库动作之前，并位于任务归属/过期/状态校验之后，
        // 既保证拒绝时没有任何副作用，也不改变跨用户 404 与状态冲突 409 的既有语义。
        if (isMockProvider(task.providerId())) {
            throw RecognitionApiException.mockResultNotConfirmable();
        }

        RecognitionCandidateRecord candidate = recognitionRepository
                .findCandidateForUpdate(candidateId, task.id())
                .orElseThrow(() -> new ResourceNotFoundException("候选不存在"));

        String recordingId = candidate.recordingId();
        if (recordingId == null) {
            recordingId = resolveExistingRecording(candidate).orElse(null);
            if (recordingId == null) {
                recordingId = createRecording(task, candidate, now);
            }
            recognitionRepository.linkCandidateRecording(candidate.id(), recordingId);
            writeExternalRefs(task, candidate, recordingId);
        }

        boolean addToLibrary = Boolean.TRUE.equals(command.addToLibrary());
        if (addToLibrary) {
            catalogRepository.addToUserLibrary(userId, recordingId, now, LIBRARY_SOURCE);
        }
        boolean inLibrary = catalogRepository.isInUserLibrary(userId, recordingId);
        if (addToLibrary) {
            eventWriter.writeAddedToLibrary(userId, task, candidate.id(), recordingId);
        }
        Instant confirmedAt = eventWriter.writeConfirmed(userId, task, candidate.id(), recordingId);
        return new RecognitionConfirmResult(task.id(), candidate.id(), recordingId, inLibrary, confirmedAt);
    }

    /** 候选外部 MBID/ISRC 命中既有 Recording 时复用，避免重复创建 */
    private Optional<String> resolveExistingRecording(RecognitionCandidateRecord candidate) {
        Map<String, String> externalIds = candidate.externalIds();
        return findExisting(externalIds, "MBID").or(() -> findExisting(externalIds, "ISRC"));
    }

    private Optional<String> findExisting(Map<String, String> externalIds, String idType) {
        String value = externalIds.get(idType);
        if (value == null || value.isBlank() || value.length() > MAX_ID_VALUE_LENGTH) {
            return Optional.empty();
        }
        return catalogRepository.findRecordingIdByExternalId(idType, value);
    }

    private String createRecording(RecognitionTaskRecord task, RecognitionCandidateRecord candidate, Instant now) {
        String workId = UUID.randomUUID().toString();
        String recordingId = UUID.randomUUID().toString();
        catalogRepository.insertWork(new CatalogWorkRecord(
                workId, candidate.title(), true, null, LOCAL_SOURCE, null, now));
        catalogRepository.insertRecording(new CatalogRecordingRecord(
                recordingId, workId, candidate.title(), candidate.artists(), candidate.durationMs(),
                DEFAULT_VERSION_TYPE, LOCAL_SOURCE, candidate.id(), now));
        return recordingId;
    }

    private void writeExternalRefs(RecognitionTaskRecord task, RecognitionCandidateRecord candidate,
                                   String recordingId) {
        String sourceProvider = task.providerId() == null || task.providerId().isBlank()
                ? LOCAL_SOURCE : task.providerId();
        candidate.externalIds().forEach((idType, idValue) -> {
            if (!ALLOWED_ID_TYPES.contains(idType) || idValue == null || idValue.isBlank()
                    || idValue.length() > MAX_ID_VALUE_LENGTH) {
                return;
            }
            catalogRepository.insertExternalRef(new ExternalRefRecord(
                    UUID.randomUUID().toString(), "RECORDING", recordingId, idType, idValue,
                    sourceProvider, "MBID".equals(idType)));
        });
    }

    /** Provider id 统一按小写比较，避免配置里出现大小写差异绕过校验 */
    private static boolean isMockProvider(String providerId) {
        return providerId != null
                && providerId.toLowerCase(Locale.ROOT).startsWith(MOCK_PROVIDER_PREFIX);
    }

    private static String requireUuid(String raw, String message) {
        if (raw == null || !UUID_PATTERN.matcher(raw).matches()) {
            throw RecognitionApiException.validationFailed(message);
        }
        return raw;
    }
}
