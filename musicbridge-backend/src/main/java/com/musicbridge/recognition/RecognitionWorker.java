package com.musicbridge.recognition;

import com.musicbridge.clips.ClipRecord;
import com.musicbridge.clips.ClipRepository;
import com.musicbridge.clips.ClipStatus;
import com.musicbridge.common.RequestContext;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.manager.ProviderBudgetExhaustedException;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.recognition.RecognitionCandidate;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.provider.recognition.RecognitionRequest;
import com.musicbridge.provider.recognition.RecognitionResult;
import com.musicbridge.security.AccessForbiddenException;
import com.musicbridge.security.ConsentService;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.security.UploadConsentRecord;
import com.musicbridge.security.UploadScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 识曲任务执行器：调用 ProviderManager，把一切失败折算为任务级状态与错误码。
 * <p>Provider 异常不得穿透到 HTTP 层；NO_MATCH 是终态而非错误。</p>
 */
@Component
public class RecognitionWorker {

    private static final Logger log = LoggerFactory.getLogger(RecognitionWorker.class);
    private static final int MAX_CANDIDATES = 20;

    private final RecognitionRepository repository;
    private final ClipRepository clipRepository;
    private final ConsentService consentService;
    private final ProviderManager providerManager;
    private final ProviderProperties providerProperties;
    private final RecognitionProperties properties;
    private final FingerprintVault fingerprintVault;
    private final MusicEventWriter musicEventWriter;
    private final RecognitionHistoryService historyService;
    private final ExecutorService callExecutor;
    private final Clock clock;

    public RecognitionWorker(RecognitionRepository repository,
                             ClipRepository clipRepository,
                             ConsentService consentService,
                             ProviderManager providerManager,
                             ProviderProperties providerProperties,
                             RecognitionProperties properties,
                             FingerprintVault fingerprintVault,
                             MusicEventWriter musicEventWriter,
                             RecognitionHistoryService historyService,
                             @Qualifier("recognitionCallExecutor") ExecutorService callExecutor,
                             Clock clock) {
        this.repository = repository;
        this.clipRepository = clipRepository;
        this.consentService = consentService;
        this.providerManager = providerManager;
        this.providerProperties = providerProperties;
        this.properties = properties;
        this.fingerprintVault = fingerprintVault;
        this.musicEventWriter = musicEventWriter;
        this.historyService = historyService;
        this.callExecutor = callExecutor;
        this.clock = clock;
    }

    public void process(String taskId) {
        Optional<RecognitionTaskRecord> found = repository.findById(taskId);
        if (found.isEmpty() || found.get().status() != RecognitionTaskStatus.PENDING) {
            fingerprintVault.remove(taskId);
            return;
        }
        RecognitionTaskRecord task = found.get();
        try {
            execute(task);
        } finally {
            fingerprintVault.remove(taskId);
        }
    }

    private void execute(RecognitionTaskRecord task) {
        Instant now = clock.instant();
        FingerprintVault.Payload payload = null;
        if (task.inputType() == RecognitionInputType.AUDIO_FINGERPRINT) {
            payload = fingerprintVault.take(task.id()).orElse(null);
            if (payload == null) {
                // 进程重启后指纹原文已丢失，契约禁止落库，只能取消
                terminal(task, RecognitionTaskStatus.CANCELLED, "INTERRUPTED_RESTART",
                        "进程重启后指纹已丢失", 0, 0);
                return;
            }
        } else if (!rawAudioStillUsable(task, now)) {
            return;
        }

        if (!repository.markRunning(task.id(), clock.instant())) {
            return;
        }
        if (!providerManager.hasAvailableRecognitionProvider(task.inputType())) {
            String unavailableCode = providerManager.recognitionUnavailableCode(task.inputType());
            String code = "PROVIDER_CONFIG_ERROR".equals(unavailableCode)
                    ? "PROVIDER_CONFIG_ERROR" : "PROVIDER_UNAVAILABLE";
            terminal(task, RecognitionTaskStatus.FAILED, code,
                    "执行时无可用识曲 Provider", 0, 0);
            return;
        }

        RequestContext context = RequestContext.withTask(task.id(), task.userId(),
                providerProperties.getPolicy().getMaxExternalCallsPerTask(),
                providerProperties.getPolicy().getMaxSwitchesPerTask());
        RecognitionRequest request = buildRequest(task, payload);

        Future<RecognitionResult> future = callExecutor.submit(
                () -> providerManager.recognize(request, context));
        try {
            RecognitionResult result = future.get(properties.getTaskTimeoutMs(), TimeUnit.MILLISECONDS);
            handleResult(task, result, context);
        } catch (TimeoutException e) {
            future.cancel(true);
            terminal(task, RecognitionTaskStatus.FAILED, "TIMEOUT",
                    "识曲任务超过总时限", context.budget().callsUsed(), context.budget().switchesUsed());
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            terminal(task, RecognitionTaskStatus.FAILED, "INTERRUPTED_RESTART",
                    "任务被中断", context.budget().callsUsed(), context.budget().switchesUsed());
        } catch (ExecutionException e) {
            handleFailure(task, e.getCause(), context);
        }
    }

    /** 开始前二次校验片段与授权；失效时直接置 CANCELLED 并返回 false */
    boolean rawAudioStillUsable(RecognitionTaskRecord task, Instant now) {
        Optional<ClipRecord> clip = clipRepository.findByIdAndUserId(task.clipId(), task.userId());
        if (clip.isEmpty() || clip.get().status() != ClipStatus.STORED
                || !clip.get().expiresAt().isAfter(now)) {
            terminal(task, RecognitionTaskStatus.CANCELLED, "CLIP_EXPIRED",
                    "片段已过期或被清理", 0, 0);
            return false;
        }
        try {
            UploadConsentRecord consent = consentService.requireActive(task.userId(), task.consentId());
            if (!UploadScope.supports(consent.scope())
                    || !consent.id().equals(clip.get().consentId())) {
                terminal(task, RecognitionTaskStatus.CANCELLED, "CONSENT_REVOKED",
                        "授权与片段不匹配", 0, 0);
                return false;
            }
        } catch (AccessForbiddenException | ResourceNotFoundException e) {
            terminal(task, RecognitionTaskStatus.CANCELLED, "CONSENT_REVOKED",
                    "上传授权已失效", 0, 0);
            return false;
        }
        return true;
    }

    private RecognitionRequest buildRequest(RecognitionTaskRecord task, FingerprintVault.Payload payload) {
        if (task.inputType() == RecognitionInputType.RAW_AUDIO) {
            return new RecognitionRequest(RecognitionInputType.RAW_AUDIO, task.clipId(), null,
                    null, task.consentId(), task.languageHint());
        }
        return new RecognitionRequest(RecognitionInputType.AUDIO_FINGERPRINT, null, payload.fingerprint(),
                payload.audioDuration(), null, task.languageHint());
    }

    private void handleResult(RecognitionTaskRecord task, RecognitionResult result, RequestContext context) {
        List<RecognitionCandidateRecord> candidates = toRecords(task, result);
        String providerId = result == null ? null : normalizeProviderId(result.providerId());
        if (candidates.isEmpty()) {
            terminal(task, RecognitionTaskStatus.NO_MATCH, providerId, null, null,
                    context.budget().callsUsed(), context.budget().switchesUsed());
            return;
        }
        repository.insertCandidates(candidates);
        boolean updated = repository.markTerminal(task.id(), RecognitionTaskStatus.SUCCEEDED, providerId,
                candidates.size(), null, null, context.budget().callsUsed(), context.budget().switchesUsed(),
                clock.instant());
        if (updated) {
            musicEventWriter.writeRecognized(task, providerId, candidates);
            historyService.recordTerminal(task, RecognitionTaskStatus.SUCCEEDED, providerId, null,
                    candidates.get(0));
        }
    }

    private void handleFailure(RecognitionTaskRecord task, Throwable cause, RequestContext context) {
        int calls = context.budget().callsUsed();
        int switches = context.budget().switchesUsed();
        if (cause instanceof ProviderBudgetExhaustedException) {
            terminal(task, RecognitionTaskStatus.FAILED, "BUDGET_EXCEEDED",
                    "外部调用预算耗尽", calls, switches);
            return;
        }
        if (cause instanceof ProviderException providerException) {
            String providerId = normalizeProviderId(providerException.providerId());
            if (providerException.errorCode() == ProviderErrorCode.NO_MATCH) {
                terminal(task, RecognitionTaskStatus.NO_MATCH, providerId, null, null, calls, switches);
                return;
            }
            String code = mapTaskErrorCode(providerException.errorCode());
            if (providerException.providerErrorCode() != null) {
                switch (providerException.providerErrorCode()) {
                    case "TIMEOUT" -> code = "PROVIDER_TIMEOUT";
                    case "NETWORK_ERROR" -> code = "PROVIDER_NETWORK_ERROR";
                    default -> {
                    }
                }
            }
            // 只落脱敏文案与原始错误码，不保存 Provider 原始响应或鉴权信息
            String providerCode = providerException.providerErrorCode();
            String codeSuffix = providerCode == null || providerCode.isBlank()
                    ? "" : "（Provider 错误码 " + providerCode.replaceAll("[\\p{Cntrl}]+", "") + "）";
            String message = "Provider 调用失败: " + providerException.errorCode().name() + codeSuffix;
            String vendorDetail = providerException.vendorDetail();
            if (vendorDetail != null && !vendorDetail.isBlank()) {
                String safeDetail = vendorDetail.replaceAll("[\\p{Cntrl}]+", " ").trim();
                if (safeDetail.length() > 160) {
                    safeDetail = safeDetail.substring(0, 160) + "…";
                }
                message += "；供应商说明: " + safeDetail;
            }
            String managerMessage = providerException.getMessage();
            if (managerMessage != null) {
                int trailIndex = managerMessage.indexOf("；调用链: ");
                if (trailIndex >= 0) {
                    // 保留前序 Provider 的错误信息，不覆盖完整切换链
                    message += managerMessage.substring(trailIndex);
                }
            }
            if (switches == 0 && isSwitchableError(providerException.errorCode())) {
                List<String> unavailable = providerManager.unavailableRecognitionProviders(
                        RecognitionInputType.RAW_AUDIO, providerId);
                if (!unavailable.isEmpty()) {
                    message += "；备用识别服务不可用: " + String.join(", ", unavailable);
                }
            }
            terminal(task, RecognitionTaskStatus.FAILED, providerId, code, message, calls, switches);
            return;
        }
        log.warn("识曲任务出现未归一化异常 recognitionId={}", task.id(), cause);
        terminal(task, RecognitionTaskStatus.FAILED, "PROVIDER_UNAVAILABLE",
                "Provider 调用异常", calls, switches);
    }

    private void terminal(RecognitionTaskRecord task, RecognitionTaskStatus status, String errorCode,
                          String errorMessage, int calls, int switches) {
        terminal(task, status, null, errorCode, errorMessage, calls, switches);
    }

    private void terminal(RecognitionTaskRecord task, RecognitionTaskStatus status, String providerId,
                          String errorCode, String errorMessage, int calls, int switches) {
        boolean updated = repository.markTerminal(task.id(), status, providerId, 0, errorCode, errorMessage,
                calls, switches, clock.instant());
        if (updated) {
            historyService.recordTerminal(task, status, providerId, errorCode, null);
        }
    }

    private static boolean isSwitchableError(ProviderErrorCode code) {
        return switch (code) {
            case QUOTA_EXCEEDED, TEMPORARY_UNAVAILABLE, UNSUPPORTED_INPUT, NO_MATCH -> true;
            default -> false;
        };
    }

    private List<RecognitionCandidateRecord> toRecords(RecognitionTaskRecord task, RecognitionResult result) {
        if (result == null || result.candidates() == null) {
            return List.of();
        }
        Instant now = clock.instant();
        List<RecognitionCandidateRecord> records = new ArrayList<>();
        int seq = 0;
        for (RecognitionCandidate candidate : result.candidates()) {
            if (seq >= MAX_CANDIDATES) {
                break;
            }
            records.add(new RecognitionCandidateRecord(
                    UUID.randomUUID().toString(),
                    task.id(),
                    seq++,
                    candidate.title() == null ? "" : candidate.title(),
                    candidate.artists(),
                    candidate.album(),
                    toDurationMs(candidate.duration()),
                    candidate.candidateReleaseHint(),
                    toConfidence(candidate.confidence()),
                    candidate.externalIds(),
                    null,
                    now));
        }
        return records;
    }

    private static Integer toDurationMs(Duration duration) {
        if (duration == null) {
            return null;
        }
        long millis = duration.toMillis();
        return (int) Math.max(0, Math.min(Integer.MAX_VALUE, millis));
    }

    private static BigDecimal toConfidence(Double confidence) {
        if (confidence == null || confidence.isNaN()) {
            return null;
        }
        double clamped = Math.max(0d, Math.min(1d, confidence));
        return BigDecimal.valueOf(clamped).setScale(3, RoundingMode.HALF_UP);
    }

    private static String normalizeProviderId(String providerId) {
        return providerId == null || providerId.isBlank() || "none".equals(providerId) ? null : providerId;
    }

    static String mapTaskErrorCode(ProviderErrorCode errorCode) {
        return switch (errorCode) {
            case NO_MATCH -> null;
            case TEMPORARY_UNAVAILABLE -> "PROVIDER_UNAVAILABLE";
            case UNSUPPORTED_INPUT -> "INVALID_AUDIO";
            case RATE_LIMITED -> "PROVIDER_RATE_LIMITED";
            case QUOTA_EXCEEDED -> "PROVIDER_QUOTA_EXCEEDED";
            case AUTH_INVALID -> "PROVIDER_AUTH_INVALID";
            case PERMISSION_DENIED -> "PROVIDER_PERMISSION_DENIED";
            case CONFIG_ERROR -> "PROVIDER_CONFIG_ERROR";
            case UPSTREAM_ERROR -> "PROVIDER_ERROR";
        };
    }
}
