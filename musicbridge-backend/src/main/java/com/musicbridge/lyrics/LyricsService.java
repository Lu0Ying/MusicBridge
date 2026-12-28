package com.musicbridge.lyrics;

import com.musicbridge.common.RequestContext;
import com.musicbridge.library.LibraryRecordingRow;
import com.musicbridge.library.LibraryRepository;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.lyrics.LyricLineDTO;
import com.musicbridge.provider.lyrics.LyricsDTO;
import com.musicbridge.provider.lyrics.LyricsQuery;
import com.musicbridge.error.UserError;
import com.musicbridge.provider.manager.ProviderBudgetExhaustedException;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.settings.SettingsRepository;
import com.musicbridge.settings.UserSettingRecord;
import com.musicbridge.web.InvalidRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 歌词查询服务：先查数据库缓存，再经 ProviderManager 调用歌词 Provider，成功后持久化。
 * <p>上游失败/无匹配均返回 available=false + reason，不影响曲库读取与其他 M1–M3 功能。</p>
 */
@Service
public class LyricsService {

    private static final Logger log = LoggerFactory.getLogger(LyricsService.class);
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final String DEFAULT_LANGUAGE = "zh-CN";
    private static final int MAX_LANGUAGE_LENGTH = 16;
    private static final int MAX_EXTERNAL_CALLS = 3;
    private static final int MAX_SWITCHES = 2;
    private static final int DEFAULT_RETRY_AFTER_SECONDS = 30;
    private static final String MOCK_PROVIDER_PREFIX = "mock-";

    private final LibraryRepository libraryRepository;
    private final ProviderManager providerManager;
    private final LyricsStore lyricsStore;
    private final SettingsRepository settingsRepository;

    public LyricsService(LibraryRepository libraryRepository,
                         ProviderManager providerManager,
                         LyricsStore lyricsStore,
                         SettingsRepository settingsRepository) {
        this.libraryRepository = libraryRepository;
        this.providerManager = providerManager;
        this.lyricsStore = lyricsStore;
        this.settingsRepository = settingsRepository;
    }

    public LyricsAvailability get(String userId, String recordingId, String languageParam,
                                  Boolean preferSyncedParam) {
        if (recordingId == null || !UUID_PATTERN.matcher(recordingId).matches()) {
            throw new InvalidRequestException("recordingId 格式非法");
        }
        LibraryRecordingRow row = libraryRepository.findDetail(userId, recordingId)
                .orElseThrow(() -> new ResourceNotFoundException("曲目不存在"));
        Map<String, String> externalIds = libraryRepository.findExternalIds(List.of(recordingId))
                .getOrDefault(recordingId, Map.of());

        UserSettingRecord setting = settingsRepository.findUserSetting(userId)
                .orElse(new UserSettingRecord(userId, DEFAULT_LANGUAGE, true));
        String language = resolveLanguage(languageParam, setting.lyricsLanguage());
        boolean preferSynced = preferSyncedParam == null
                ? setting.lyricsPreferSynced() : preferSyncedParam;

        Optional<StoredLyrics> stored = lyricsStore.find(recordingId);
        if (stored.isPresent()) {
            StoredLyrics value = stored.get();
            return LyricsAvailability.available(recordingId, value.lyricsId(), value.providerId(),
                    null, value.language(), value.plainText(), LrcParser.normalize(value.lines()));
        }

        LyricsQuery query = new LyricsQuery(
                externalIds.get("MBID"),
                row.recordingTitle(),
                String.join(", ", row.artists()),
                row.releaseTitle(),
                row.durationMs() == null ? null : Duration.ofMillis(row.durationMs()),
                language,
                preferSynced);
        LyricsDTO result;
        try {
            result = providerManager.fetchLyrics(query,
                    RequestContext.withBudget(userId, MAX_EXTERNAL_CALLS, MAX_SWITCHES));
        } catch (ProviderException e) {
            return fromFailure(recordingId, e);
        } catch (ProviderBudgetExhaustedException e) {
            return LyricsAvailability.unavailable(recordingId, "UPSTREAM_LIMITED",
                    "歌词查询超出外部调用预算", DEFAULT_RETRY_AFTER_SECONDS);
        }
        if (result == null || !result.hasMatch()) {
            return LyricsAvailability.unavailable(recordingId, "NO_LYRICS", "未找到匹配歌词", null);
        }
        String sourceProvider = result.source() == null ? null : result.source().provider();
        if (isMockProvider(sourceProvider)) {
            return LyricsAvailability.unavailable(recordingId, "MOCK_RESULT_NOT_USABLE",
                    "示例歌词不可用，不作为正式结果展示", null);
        }
        if (sourceProvider == null || sourceProvider.isBlank()) {
            return LyricsAvailability.unavailable(recordingId, "PROVIDER_UNAVAILABLE",
                    "歌词来源信息缺失", null);
        }
        String plainText = blankToNull(result.plainText());
        List<LyricLineDTO> lines = LrcParser.normalize(result.lines());
        if (plainText == null && lines.isEmpty()) {
            return LyricsAvailability.unavailable(recordingId, "NO_LYRICS", "未找到匹配歌词", null);
        }
        String resultLanguage = result.language() == null || result.language().isBlank()
                ? language : result.language().trim();
        if (resultLanguage.toLowerCase(Locale.ROOT).startsWith("zh")) {
            StringBuilder text = new StringBuilder(plainText == null ? "" : plainText);
            for (LyricLineDTO line : lines) {
                text.append(line.text()).append('\n');
            }
            String detected = ChineseScriptDetector.detect(text.toString());
            if (detected != null) {
                resultLanguage = detected;
            }
        }
        String sourceRecordId = result.source() == null ? null : result.source().recordId();
        String lyricsId = result.lyricsId();
        boolean persisted = true;
        UserError persistenceError = null;
        try {
            Optional<StoredLyrics> saved = lyricsStore.save(recordingId, resultLanguage, sourceProvider,
                    plainText, lines);
            if (saved.isPresent()) {
                lyricsId = saved.get().lyricsId();
            } else {
                persisted = false;
                persistenceError = UserError.fromCode("LYRICS_PERSIST_FAILED",
                        "歌词已获取，但保存到本地失败，本次仍可查看", "lyrics", null);
            }
        } catch (RuntimeException e) {
            // 持久化失败不影响本次歌词返回，也不影响曲库/识别链路
            persisted = false;
            persistenceError = UserError.fromCode("LYRICS_PERSIST_FAILED",
                    "歌词已获取，但保存到本地失败，本次仍可查看", "lyrics", null);
            log.warn("歌词持久化失败 recordingId={} errorType={}", recordingId,
                    e.getClass().getSimpleName());
        }
        return LyricsAvailability.availableWithPersistence(recordingId, lyricsId, sourceProvider,
                sourceRecordId, resultLanguage, plainText, lines, persisted, persistenceError);
    }

    private LyricsAvailability fromFailure(String recordingId, ProviderException exception) {
        String providerCode = exception.providerErrorCode();
        if ("TIMEOUT".equals(providerCode)) {
            return LyricsAvailability.unavailable(recordingId, "LYRICS_TIMEOUT",
                    "歌词来源响应超时，请检查网络后重试", null);
        }
        if ("NETWORK_ERROR".equals(providerCode)) {
            return LyricsAvailability.unavailable(recordingId, "LYRICS_NETWORK_ERROR",
                    "无法连接歌词来源，请检查网络后重试", null);
        }
        if ("INVALID_RESPONSE".equals(providerCode)) {
            return LyricsAvailability.unavailable(recordingId, "LYRICS_FORMAT_ERROR",
                    "歌词来源返回的数据格式异常，无法解析", null);
        }
        return switch (exception.errorCode()) {
            case NO_MATCH -> LyricsAvailability.unavailable(recordingId, "NO_LYRICS", "未找到匹配歌词", null);
            case RATE_LIMITED -> LyricsAvailability.unavailable(recordingId,
                    "UPSTREAM_LIMITED", "歌词来源限流，请稍后重试",
                    retryAfterSeconds(exception.retryAfter()));
            case QUOTA_EXCEEDED -> LyricsAvailability.unavailable(recordingId,
                    "QUOTA_EXCEEDED", "歌词来源额度已用尽", null);
            default -> LyricsAvailability.unavailable(recordingId, "PROVIDER_UNAVAILABLE",
                    "歌词来源暂不可用", null);
        };
    }

    private static Integer retryAfterSeconds(Duration retryAfter) {
        if (retryAfter == null || retryAfter.isNegative() || retryAfter.isZero()) {
            return DEFAULT_RETRY_AFTER_SECONDS;
        }
        return (int) Math.max(1, retryAfter.toSeconds());
    }

    private static String resolveLanguage(String param, String setting) {
        if (param != null && !param.isBlank()) {
            String language = param.trim();
            if (language.length() > MAX_LANGUAGE_LENGTH) {
                throw new InvalidRequestException("language 长度不能超过 16");
            }
            return language;
        }
        if (setting == null || setting.isBlank()) {
            return DEFAULT_LANGUAGE;
        }
        return setting.trim();
    }

    private static boolean isMockProvider(String providerId) {
        return providerId != null && providerId.toLowerCase(Locale.ROOT).startsWith(MOCK_PROVIDER_PREFIX);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
