package com.musicbridge.lyricsdraft;

import com.musicbridge.common.RequestContext;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.error.ErrorCatalog;
import com.musicbridge.library.LibraryRepository;
import com.musicbridge.provider.MusicProvider;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.health.ProviderConfigStatus;
import com.musicbridge.provider.lyricsdraft.LyricsDraftProvider;
import com.musicbridge.provider.lyricsdraft.LyricsDraftRequest;
import com.musicbridge.provider.lyricsdraft.LyricsDraftResult;
import com.musicbridge.provider.manager.ProviderBudgetExhaustedException;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.registry.ProviderRegistry;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.settings.SettingsRepository;
import com.musicbridge.settings.UserSettingRecord;
import com.musicbridge.web.InvalidRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * M7 AI 原创歌词草稿服务：
 * <ul>
 *   <li>每用户开关默认关闭，关闭时后端拒绝生成；</li>
 *   <li>只使用用户主动输入的创作要求，绝不读取 Recording 原歌词或调用 LRCLIB；</li>
 *   <li>输出独立保存为 AI_DRAFT 草稿，不写 lyrics/lyric_line，不伪造时间轴；</li>
 *   <li>生成失败不创建伪成功草稿；草稿 CRUD 全部按用户隔离。</li>
 * </ul>
 */
@Service
public class LyricsDraftService {

    private static final Logger log = LoggerFactory.getLogger(LyricsDraftService.class);
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final String PROVIDER_ID = "openai-compatible";
    private static final String DRAFT_TYPE = "AI_DRAFT";
    private static final String STATUS_DRAFT = "DRAFT";
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 50;
    private static final long MAX_OFFSET = 10_000_000L;
    private static final int MAX_THEME = 500;
    private static final int MAX_MOOD = 200;
    private static final int MAX_STYLE = 200;
    private static final int MAX_STRUCTURE = 200;
    private static final int MAX_LANGUAGE = 16;
    private static final int MAX_CONTENT = 50_000;
    private static final String[] PROHIBITED_PHRASES = {
            "原版歌词", "原词", "完整歌词", "官方歌词", "续写", "补写", "补全歌词",
            "还原歌词", "复刻", "仿写", "抄袭", "模仿歌词", "existing lyrics",
            "copyrighted lyrics", "reproduce", "imitate"
    };

    private final LyricsDraftRepository repository;
    private final SettingsRepository settingsRepository;
    private final LibraryRepository libraryRepository;
    private final ProviderManager providerManager;
    private final ProviderRegistry providerRegistry;
    private final ProviderProperties providerProperties;
    private final Clock clock;

    public LyricsDraftService(LyricsDraftRepository repository,
                              SettingsRepository settingsRepository,
                              LibraryRepository libraryRepository,
                              ProviderManager providerManager,
                              ProviderRegistry providerRegistry,
                              ProviderProperties providerProperties,
                              Clock clock) {
        this.repository = repository;
        this.settingsRepository = settingsRepository;
        this.libraryRepository = libraryRepository;
        this.providerManager = providerManager;
        this.providerRegistry = providerRegistry;
        this.providerProperties = providerProperties;
        this.clock = clock;
    }

    public LyricsDraftView generate(String userId, GenerateRequest request) {
        UserSettingRecord setting = settingsRepository.findUserSetting(userId)
                .orElse(new UserSettingRecord(userId, "zh-CN", true, "argos", "zh-CN", false));
        if (!setting.aiLyricsEnabled()) {
            throw error(HttpStatus.FORBIDDEN, "AI_FEATURE_DISABLED", null);
        }
        ValidatedInput input = validateInput(request);
        String recordingId = validateRecordingAssociation(userId, request.recordingId());
        requireProviderReady();

        LyricsDraftResult result;
        try {
            result = providerManager.generateLyricsDraftFrom(PROVIDER_ID,
                    new LyricsDraftRequest(input.theme(), input.targetLanguage(), input.mood(),
                            input.style(), input.structure()),
                    RequestContext.withBudget(userId, 1, 0));
        } catch (ProviderException e) {
            throw mapProviderFailure(e);
        } catch (ProviderBudgetExhaustedException e) {
            throw error(HttpStatus.TOO_MANY_REQUESTS, "AI_RATE_LIMITED", null);
        } catch (RuntimeException e) {
            log.warn("AI 歌词草稿生成异常 type={}", e.getClass().getSimpleName());
            throw error(HttpStatus.BAD_GATEWAY, "AI_GENERATION_FAILED", null);
        }
        if (result == null) {
            throw error(HttpStatus.BAD_GATEWAY, "AI_GENERATION_FAILED", null);
        }
        if (isMockProvider(result.providerId())) {
            throw error(HttpStatus.FORBIDDEN, "MOCK_RESULT_NOT_USABLE", null);
        }
        String content = validateGeneratedContent(result.content());
        String model = result.model() == null || result.model().isBlank()
                ? providerProperties.settingFor(PROVIDER_ID).getModel() : result.model();
        String providerId = result.providerId() == null || result.providerId().isBlank()
                ? PROVIDER_ID : result.providerId();
        Instant now = clock.instant();
        LyricsDraftRecord draft = new LyricsDraftRecord(
                UUID.randomUUID().toString(), userId, recordingId, DRAFT_TYPE, STATUS_DRAFT,
                content, input.targetLanguage(), providerId, model, input.theme(),
                input.mood(), input.style(), input.structure(), now, now);
        try {
            repository.insert(draft);
        } catch (RuntimeException e) {
            log.warn("AI 歌词草稿保存失败 userId={} type={}", userId, e.getClass().getSimpleName());
            throw error(HttpStatus.INTERNAL_SERVER_ERROR, "AI_DRAFT_SAVE_FAILED", null);
        }
        log.info("AI 歌词草稿已生成 draftId={} provider={} model={}", draft.id(), providerId, model);
        return LyricsDraftView.from(draft);
    }

    public LyricsDraftPage list(String userId, Integer page, Integer size, String recordingId) {
        int resolvedPage = page == null ? 0 : page;
        int resolvedSize = size == null ? DEFAULT_PAGE_SIZE : size;
        if (resolvedPage < 0) {
            throw new InvalidRequestException("page 不能为负数");
        }
        if (resolvedSize < 1 || resolvedSize > MAX_PAGE_SIZE) {
            throw new InvalidRequestException("size 必须在 1–50 之间");
        }
        long offset = (long) resolvedPage * resolvedSize;
        if (offset > MAX_OFFSET) {
            throw new InvalidRequestException("page 超出允许范围");
        }
        String recordingFilter = null;
        if (recordingId != null && !recordingId.isBlank()) {
            recordingFilter = requireUuid(recordingId, "recordingId 格式非法");
        }
        long total = repository.count(userId, recordingFilter);
        List<LyricsDraftView> items = total == 0 ? List.of()
                : repository.findPage(userId, recordingFilter, (int) offset, resolvedSize).stream()
                .map(LyricsDraftView::from).toList();
        int totalPages = total == 0 ? 0 : (int) ((total + resolvedSize - 1) / resolvedSize);
        return new LyricsDraftPage(items, resolvedPage, resolvedSize, total, totalPages);
    }

    public LyricsDraftView get(String userId, String draftId) {
        String id = requireUuid(draftId, "draftId 格式非法");
        LyricsDraftRecord draft = repository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> error(HttpStatus.NOT_FOUND, "AI_DRAFT_NOT_FOUND", null));
        return LyricsDraftView.from(draft);
    }

    public LyricsDraftView update(String userId, String draftId, String content) {
        String id = requireUuid(draftId, "draftId 格式非法");
        String cleaned = validateEditedContent(content);
        repository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> error(HttpStatus.NOT_FOUND, "AI_DRAFT_NOT_FOUND", null));
        boolean updated;
        try {
            updated = repository.updateContent(id, userId, cleaned, clock.instant());
        } catch (RuntimeException e) {
            log.warn("AI 歌词草稿更新失败 draftId={} type={}", id, e.getClass().getSimpleName());
            throw error(HttpStatus.INTERNAL_SERVER_ERROR, "AI_DRAFT_SAVE_FAILED", null);
        }
        if (!updated) {
            throw error(HttpStatus.NOT_FOUND, "AI_DRAFT_NOT_FOUND", null);
        }
        return get(userId, id);
    }

    public void delete(String userId, String draftId) {
        String id = requireUuid(draftId, "draftId 格式非法");
        boolean deleted;
        try {
            deleted = repository.deleteByIdAndUserId(id, userId);
        } catch (RuntimeException e) {
            log.warn("AI 歌词草稿删除失败 draftId={} type={}", id, e.getClass().getSimpleName());
            throw error(HttpStatus.INTERNAL_SERVER_ERROR, "AI_DRAFT_SAVE_FAILED", null);
        }
        if (!deleted) {
            throw error(HttpStatus.NOT_FOUND, "AI_DRAFT_NOT_FOUND", null);
        }
    }

    private ValidatedInput validateInput(GenerateRequest request) {
        if (request == null) {
            throw error(HttpStatus.BAD_REQUEST, "AI_INPUT_INVALID", "创作要求不能为空。");
        }
        String theme = requiredField(request.theme(), "创作主题", MAX_THEME);
        String targetLanguage = requiredField(request.targetLanguage(), "目标语言", MAX_LANGUAGE);
        String mood = optionalField(request.mood(), "情绪/风格", MAX_MOOD);
        String style = optionalField(request.style(), "风格", MAX_STYLE);
        String structure = optionalField(request.structure(), "结构要求", MAX_STRUCTURE);
        String combined = String.join(" ", theme,
                mood == null ? "" : mood, style == null ? "" : style, structure == null ? "" : structure)
                .toLowerCase(Locale.ROOT);
        for (String phrase : PROHIBITED_PHRASES) {
            if (combined.contains(phrase)) {
                throw error(HttpStatus.BAD_REQUEST, "AI_INPUT_INVALID",
                        "仅支持生成全新的原创歌词，不支持还原、续写或高度仿写已有歌曲歌词。");
            }
        }
        if (combined.contains("《") && (combined.contains("歌词") || combined.contains("lyrics"))) {
            throw error(HttpStatus.BAD_REQUEST, "AI_INPUT_INVALID",
                    "仅支持生成全新的原创歌词，不支持还原、续写或高度仿写已有歌曲歌词。");
        }
        return new ValidatedInput(theme, targetLanguage, mood, style, structure);
    }

    private String validateRecordingAssociation(String userId, String rawRecordingId) {
        if (rawRecordingId == null || rawRecordingId.isBlank()) {
            return null;
        }
        String recordingId = requireUuid(rawRecordingId, "recordingId 格式非法");
        libraryRepository.findDetail(userId, recordingId)
                .orElseThrow(() -> new ResourceNotFoundException("曲目不存在"));
        return recordingId;
    }

    private void requireProviderReady() {
        MusicProvider provider = providerRegistry.find(PROVIDER_ID).orElse(null);
        if (!(provider instanceof LyricsDraftProvider)) {
            throw error(HttpStatus.SERVICE_UNAVAILABLE, "AI_PROVIDER_NOT_CONFIGURED", null);
        }
        ProviderProperties.ProviderSetting setting = providerProperties.settingFor(PROVIDER_ID);
        ProviderConfigStatus status = provider.checkConfig();
        if (!setting.isEnabled() || !status.ready()) {
            Map<String, Object> details = new LinkedHashMap<>();
            if (!setting.isEnabled()) {
                details.put("providerEnabled", false);
            }
            if (!status.missingItems().isEmpty()) {
                details.put("missingConfigItems", status.missingItems());
            }
            throw error(HttpStatus.SERVICE_UNAVAILABLE, "AI_PROVIDER_NOT_CONFIGURED", null, details);
        }
    }

    private String validateGeneratedContent(String raw) {
        if (raw == null) {
            throw error(HttpStatus.BAD_GATEWAY, "AI_OUTPUT_EMPTY", null);
        }
        String content = raw.trim();
        if (content.isEmpty()) {
            throw error(HttpStatus.BAD_GATEWAY, "AI_OUTPUT_EMPTY", null);
        }
        if (content.startsWith("无法协助生成已有歌曲歌词")) {
            throw error(HttpStatus.BAD_REQUEST, "AI_INPUT_INVALID",
                    "创作要求包含不受支持的已有歌曲歌词生成请求。");
        }
        if (content.length() > MAX_CONTENT || containsInvalidControl(content.replace("\r", "")
                .replace("\n", "").replace("\t", ""))) {
            throw error(HttpStatus.BAD_GATEWAY, "AI_OUTPUT_FORMAT_INVALID", null);
        }
        return content;
    }

    private String validateEditedContent(String raw) {
        if (raw == null) {
            throw error(HttpStatus.BAD_REQUEST, "AI_DRAFT_CONTENT_INVALID", null);
        }
        String content = raw.trim();
        if (content.isEmpty() || content.length() > MAX_CONTENT
                || containsInvalidControl(content.replace("\r", "").replace("\n", "").replace("\t", ""))) {
            throw error(HttpStatus.BAD_REQUEST, "AI_DRAFT_CONTENT_INVALID", null);
        }
        return content;
    }

    private LyricsDraftApiException mapProviderFailure(ProviderException exception) {
        String providerCode = exception.providerErrorCode();
        if ("TIMEOUT".equals(providerCode)) {
            return error(HttpStatus.GATEWAY_TIMEOUT, "AI_TIMEOUT", null);
        }
        if ("NETWORK_ERROR".equals(providerCode)) {
            return error(HttpStatus.BAD_GATEWAY, "AI_NETWORK_ERROR", null);
        }
        if ("INVALID_RESPONSE".equals(providerCode)) {
            return error(HttpStatus.BAD_GATEWAY, "AI_OUTPUT_FORMAT_INVALID", null);
        }
        if ("EMPTY_OUTPUT".equals(providerCode)) {
            return error(HttpStatus.BAD_GATEWAY, "AI_OUTPUT_EMPTY", null);
        }
        if ("INPUT_INVALID".equals(providerCode)) {
            return error(HttpStatus.BAD_REQUEST, "AI_INPUT_INVALID", null);
        }
        if ("CONFIG_MISSING".equals(providerCode)) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "AI_PROVIDER_NOT_CONFIGURED", null);
        }
        if ("AUTH_INVALID".equals(providerCode)) {
            return error(HttpStatus.BAD_GATEWAY, "AI_API_KEY_INVALID", null);
        }
        if ("QUOTA_EXCEEDED".equals(providerCode)) {
            return error(HttpStatus.TOO_MANY_REQUESTS, "AI_QUOTA_EXCEEDED", null);
        }
        if ("RATE_LIMITED".equals(providerCode)) {
            Map<String, Object> details = new LinkedHashMap<>();
            if (exception.retryAfter() != null) {
                details.put("retryAfterSeconds", Math.max(1, exception.retryAfter().toSeconds()));
            }
            return error(HttpStatus.TOO_MANY_REQUESTS, "AI_RATE_LIMITED", null, details);
        }
        if ("PROVIDER_UNAVAILABLE".equals(providerCode)) {
            return error(HttpStatus.BAD_GATEWAY, "AI_PROVIDER_UNAVAILABLE", null);
        }
        return switch (exception.errorCode()) {
            case CONFIG_ERROR -> error(HttpStatus.SERVICE_UNAVAILABLE, "AI_PROVIDER_NOT_CONFIGURED", null);
            case AUTH_INVALID -> error(HttpStatus.BAD_GATEWAY, "AI_API_KEY_INVALID", null);
            case PERMISSION_DENIED -> error(HttpStatus.BAD_GATEWAY, "AI_API_KEY_INVALID", null);
            case QUOTA_EXCEEDED -> error(HttpStatus.TOO_MANY_REQUESTS, "AI_QUOTA_EXCEEDED", null);
            case RATE_LIMITED -> error(HttpStatus.TOO_MANY_REQUESTS, "AI_RATE_LIMITED", null);
            case TEMPORARY_UNAVAILABLE -> error(HttpStatus.BAD_GATEWAY, "AI_PROVIDER_UNAVAILABLE", null);
            case UNSUPPORTED_INPUT -> error(HttpStatus.BAD_REQUEST, "AI_INPUT_INVALID", null);
            case NO_MATCH -> error(HttpStatus.BAD_GATEWAY, "AI_OUTPUT_EMPTY", null);
            case UPSTREAM_ERROR -> error(HttpStatus.BAD_GATEWAY, "AI_PROVIDER_UNAVAILABLE", null);
        };
    }

    private static LyricsDraftApiException error(HttpStatus status, String code, String message) {
        return error(status, code, message, null);
    }

    private static LyricsDraftApiException error(HttpStatus status, String code, String message,
                                                 Map<String, Object> details) {
        String catalog = ErrorCatalog.messageOf(code);
        String actual = message != null && !message.isBlank() ? message
                : catalog != null && !catalog.isBlank() ? catalog : "歌词草稿操作失败。";
        return new LyricsDraftApiException(status, code, actual, details);
    }

    private static String requiredField(String raw, String label, int maxLength) {
        if (raw == null || raw.isBlank()) {
            throw error(HttpStatus.BAD_REQUEST, "AI_INPUT_INVALID", label + "不能为空。");
        }
        return optionalField(raw, label, maxLength);
    }

    private static String optionalField(String raw, String label, int maxLength) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.length() > maxLength || containsInvalidControl(value)) {
            throw error(HttpStatus.BAD_REQUEST, "AI_INPUT_INVALID", label + "格式非法或过长。");
        }
        return value;
    }

    private static boolean containsInvalidControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                return true;
            }
        }
        return false;
    }

    private static boolean isMockProvider(String providerId) {
        return providerId != null && providerId.toLowerCase(Locale.ROOT).startsWith("mock-");
    }

    private static String requireUuid(String raw, String message) {
        if (raw == null || !UUID_PATTERN.matcher(raw).matches()) {
            throw new InvalidRequestException(message);
        }
        return raw;
    }

    public record GenerateRequest(String recordingId, String theme, String targetLanguage,
                                  String mood, String style, String structure) {
    }

    private record ValidatedInput(String theme, String targetLanguage, String mood,
                                  String style, String structure) {
    }
}
