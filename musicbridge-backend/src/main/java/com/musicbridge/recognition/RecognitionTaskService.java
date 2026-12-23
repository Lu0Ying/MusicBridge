package com.musicbridge.recognition;

import com.musicbridge.clips.ClipRecord;
import com.musicbridge.clips.ClipRepository;
import com.musicbridge.clips.ClipStatus;
import com.musicbridge.common.TraceContext;
import com.musicbridge.provider.cache.CacheKeys;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.security.AccessForbiddenException;
import com.musicbridge.security.ConsentService;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.security.UploadConsentRecord;
import com.musicbridge.security.UploadScope;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 识曲任务提交与查询：只做策略编排，选路与重试由 ProviderManager 负责。
 *
 * <p>提交阶段的失败分为两类：请求本身不合法（400 INVALID_INPUT）、
 * 或确实没有任何符合 inputType/能力/配置的可用 Provider（503 PROVIDER_UNAVAILABLE）。
 * Provider 已选中后的调用失败只写任务级错误码。</p>
 */
@Service
public class RecognitionTaskService {

    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern FINGERPRINT_PATTERN = Pattern.compile("^[A-Za-z0-9+/=_-]+$");
    private static final int FINGERPRINT_MIN_LENGTH = 16;
    private static final int FINGERPRINT_MAX_LENGTH = 8192;
    private static final int MIN_AUDIO_SECONDS = 1;
    private static final int MAX_AUDIO_SECONDS = 300;
    private static final int MAX_LANGUAGE_HINT_LENGTH = 16;

    private final RecognitionRepository repository;
    private final ClipRepository clipRepository;
    private final ConsentService consentService;
    private final ProviderManager providerManager;
    private final RecognitionProperties properties;
    private final RecognitionQueue queue;
    private final FingerprintVault fingerprintVault;
    private final Clock clock;

    public RecognitionTaskService(RecognitionRepository repository,
                                  ClipRepository clipRepository,
                                  ConsentService consentService,
                                  ProviderManager providerManager,
                                  RecognitionProperties properties,
                                  RecognitionQueue queue,
                                  FingerprintVault fingerprintVault,
                                  Clock clock) {
        this.repository = repository;
        this.clipRepository = clipRepository;
        this.consentService = consentService;
        this.providerManager = providerManager;
        this.properties = properties;
        this.queue = queue;
        this.fingerprintVault = fingerprintVault;
        this.clock = clock;
    }

    public RecognitionSubmitResult submit(String userId, RecognitionSubmitCommand command) {
        Instant now = clock.instant();
        ValidatedInput input = validate(userId, command, now);
        String dedupeKey = input.dedupeKey();

        Optional<RecognitionTaskRecord> reusable = findReusable(userId, dedupeKey, now);
        if (reusable.isPresent()) {
            return new RecognitionSubmitResult(reusable.get(), true);
        }

        // 仅当确实不存在任何符合条件（启用、未停用/冷却、熔断非 OPEN、配置完整）的 Provider 时返回 503
        if (!providerManager.hasAvailableRecognitionProvider(input.inputType())) {
            String unavailableCode = providerManager.recognitionUnavailableCode(input.inputType());
            if ("PROVIDER_CONFIG_ERROR".equals(unavailableCode)) {
                throw RecognitionApiException.providerConfigError();
            }
            throw RecognitionApiException.providerUnavailable();
        }

        if (repository.countActiveByUserId(userId) >= properties.getMaxActivePerUser()) {
            throw RecognitionApiException.tooManyActiveTasks();
        }

        queue.reserve();
        String taskId = UUID.randomUUID().toString();
        RecognitionTaskRecord task = new RecognitionTaskRecord(
                taskId, userId, input.inputType(), input.clipId(), input.consentId(),
                input.fingerprintSha256(), dedupeKey, input.languageHint(),
                RecognitionTaskStatus.PENDING, null, 0, null, null, 0, 0,
                TraceContext.currentOrNew(), now, null, null, now.plus(properties.getResultRetention()));
        try {
            repository.insertTask(task);
        } catch (DuplicateKeyException e) {
            queue.release();
            return repository.findActive(userId, dedupeKey)
                    .map(existing -> new RecognitionSubmitResult(existing, true))
                    .orElseThrow(() -> e);
        } catch (RuntimeException e) {
            queue.release();
            throw e;
        }

        if (input.fingerprint() != null) {
            fingerprintVault.put(taskId, input.fingerprint(), input.audioDuration());
        }
        try {
            queue.dispatch(taskId);
        } catch (RuntimeException e) {
            fingerprintVault.remove(taskId);
            throw e;
        }
        return new RecognitionSubmitResult(task, false);
    }

    public RecognitionTaskView get(String userId, String recognitionId) {
        if (recognitionId == null || !UUID_PATTERN.matcher(recognitionId).matches()) {
            throw RecognitionApiException.validationFailed("recognitionId 格式非法");
        }
        RecognitionTaskRecord task = repository.findByIdAndUserId(recognitionId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("识别任务不存在"));
        if (!clock.instant().isBefore(task.expiresAt())) {
            throw new ResourceNotFoundException("识别任务已过期");
        }
        List<RecognitionCandidateRecord> candidates = task.status() == RecognitionTaskStatus.SUCCEEDED
                ? repository.findCandidates(task.id()) : List.of();
        return new RecognitionTaskView(task, candidates);
    }

    private Optional<RecognitionTaskRecord> findReusable(String userId, String dedupeKey, Instant now) {
        Optional<RecognitionTaskRecord> active = repository.findActive(userId, dedupeKey);
        if (active.isPresent()) {
            return active;
        }
        return repository.findLatest(userId, dedupeKey)
                .filter(task -> reusableWithinWindow(task, now));
    }

    private boolean reusableWithinWindow(RecognitionTaskRecord task, Instant now) {
        if (!now.isBefore(task.expiresAt())) {
            return false;
        }
        if (task.status() == RecognitionTaskStatus.SUCCEEDED) {
            return task.requestedAt().isAfter(now.minus(properties.getResultRetention()));
        }
        if (task.status() == RecognitionTaskStatus.NO_MATCH) {
            return task.requestedAt().isAfter(now.minus(properties.getNoMatchReuseWindow()));
        }
        return false;
    }

    private ValidatedInput validate(String userId, RecognitionSubmitCommand command, Instant now) {
        RecognitionInputType inputType = parseInputType(command.inputType());
        String languageHint = normalizeLanguageHint(command.languageHint());
        if (inputType == RecognitionInputType.RAW_AUDIO) {
            return validateRawAudio(userId, command, languageHint, now);
        }
        return validateFingerprint(command, languageHint, inputType);
    }

    private ValidatedInput validateRawAudio(String userId, RecognitionSubmitCommand command,
                                            String languageHint, Instant now) {
        if (command.fingerprint() != null || command.audioDurationSeconds() != null) {
            throw RecognitionApiException.invalidInput("RAW_AUDIO 不得携带指纹字段");
        }
        String clipId = requireUuid(command.clipId(), "clipId 格式非法");
        String consentId = requireUuid(command.consentId(), "consentId 格式非法");
        ClipRecord clip = clipRepository.findByIdAndUserId(clipId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("片段不存在"));
        if (clip.status() != ClipStatus.STORED || !clip.expiresAt().isAfter(now)) {
            throw new ResourceNotFoundException("片段已过期");
        }
        UploadConsentRecord consent = consentService.requireActive(userId, consentId);
        if (!UploadScope.supports(consent.scope())) {
            throw new AccessForbiddenException("上传授权 scope 不支持识曲");
        }
        if (!consent.id().equals(clip.consentId())) {
            throw new AccessForbiddenException("上传授权与片段不一致");
        }
        String dedupeKey = CacheKeys.sha256(RecognitionInputType.RAW_AUDIO.name() + "|" + clipId);
        return new ValidatedInput(RecognitionInputType.RAW_AUDIO, clipId, consentId, null, null,
                null, languageHint, dedupeKey);
    }

    private ValidatedInput validateFingerprint(RecognitionSubmitCommand command, String languageHint,
                                               RecognitionInputType inputType) {
        if (command.clipId() != null || command.consentId() != null) {
            throw RecognitionApiException.invalidInput("AUDIO_FINGERPRINT 不得携带 clipId/consentId");
        }
        String fingerprint = command.fingerprint();
        if (fingerprint == null || fingerprint.isBlank()) {
            throw RecognitionApiException.invalidInput("fingerprint 不能为空");
        }
        if (fingerprint.length() < FINGERPRINT_MIN_LENGTH || fingerprint.length() > FINGERPRINT_MAX_LENGTH
                || !FINGERPRINT_PATTERN.matcher(fingerprint).matches()) {
            throw RecognitionApiException.invalidInput("fingerprint 格式或长度非法");
        }
        Integer seconds = command.audioDurationSeconds();
        if (seconds == null || seconds < MIN_AUDIO_SECONDS || seconds > MAX_AUDIO_SECONDS) {
            throw RecognitionApiException.invalidInput("audioDurationSeconds 必须在 1–300 之间");
        }
        String fingerprintSha256 = CacheKeys.sha256(fingerprint);
        String dedupeKey = CacheKeys.sha256(inputType.name() + "|" + fingerprintSha256);
        return new ValidatedInput(inputType, null, null, fingerprint, fingerprintSha256,
                Duration.ofSeconds(seconds), languageHint, dedupeKey);
    }

    private static RecognitionInputType parseInputType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw RecognitionApiException.invalidInput("inputType 不能为空");
        }
        try {
            return RecognitionInputType.valueOf(raw);
        } catch (IllegalArgumentException e) {
            throw RecognitionApiException.invalidInput("inputType 仅支持 RAW_AUDIO/AUDIO_FINGERPRINT");
        }
    }

    private static String normalizeLanguageHint(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        if (raw.length() > MAX_LANGUAGE_HINT_LENGTH) {
            throw RecognitionApiException.invalidInput("languageHint 长度不能超过 16");
        }
        return raw;
    }

    private static String requireUuid(String raw, String message) {
        if (raw == null || !UUID_PATTERN.matcher(raw).matches()) {
            throw RecognitionApiException.invalidInput(message);
        }
        return raw;
    }

    private record ValidatedInput(RecognitionInputType inputType,
                                  String clipId,
                                  String consentId,
                                  String fingerprint,
                                  String fingerprintSha256,
                                  Duration audioDuration,
                                  String languageHint,
                                  String dedupeKey) {
    }
}
