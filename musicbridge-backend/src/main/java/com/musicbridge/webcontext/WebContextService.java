package com.musicbridge.webcontext;

import com.musicbridge.library.LibraryRecordingRow;
import com.musicbridge.library.LibraryRepository;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.web.InvalidRequestException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 网页上下文服务：
 * <ul>
 *   <li>扩展主动提交（clientContextId 幂等去重），不接受音频/页面敏感数据；</li>
 *   <li>桌面端读取并可将上下文关联到当前用户曲库中的 Recording；</li>
 *   <li>网页上下文独立存储，不改写歌曲元数据。</li>
 * </ul>
 */
@Service
public class WebContextService {

    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final int MAX_TITLE = 512;
    private static final int MAX_URL = 2048;
    private static final int MAX_ORIGIN = 255;
    private static final int MAX_PLAYBACK_MS = 24 * 60 * 60 * 1000;
    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 100;
    private static final long MAX_OFFSET = 10_000_000L;
    private static final Duration MAX_CLOCK_SKEW = Duration.ofMinutes(5);

    private final WebContextRepository repository;
    private final LibraryRepository libraryRepository;
    private final Clock clock;

    public WebContextService(WebContextRepository repository,
                             LibraryRepository libraryRepository,
                             Clock clock) {
        this.repository = repository;
        this.libraryRepository = libraryRepository;
        this.clock = clock;
    }

    @Transactional
    public CreateResult create(String userId, CreateCommand command) {
        if (command == null) {
            throw new InvalidRequestException("请求体不能为空");
        }
        String clientContextId = requireUuid(command.clientContextId(), "clientContextId 格式非法");
        Optional<WebContextRecord> existing = repository.findByClientId(userId, clientContextId);
        if (existing.isPresent()) {
            return new CreateResult(existing.get(), true);
        }
        Validated validated = validate(command);
        Instant now = clock.instant();
        WebContextRecord record = new WebContextRecord(
                UUID.randomUUID().toString(), userId, clientContextId, validated.pageTitle(),
                validated.pageUrl(), validated.pageOrigin(), validated.videoTitle(),
                validated.playbackPositionMs(), validated.capturedAt(), null, now, now);
        try {
            repository.insert(record);
        } catch (DuplicateKeyException race) {
            WebContextRecord winner = repository.findByClientId(userId, clientContextId)
                    .orElseThrow(() -> race);
            return new CreateResult(winner, true);
        }
        return new CreateResult(record, false);
    }

    public WebContextPage page(String userId, Integer page, Integer size, String recordingId) {
        int resolvedPage = page == null ? 0 : page;
        int resolvedSize = size == null ? DEFAULT_SIZE : size;
        if (resolvedPage < 0) {
            throw new InvalidRequestException("page 不能为负数");
        }
        if (resolvedSize < 1 || resolvedSize > MAX_SIZE) {
            throw new InvalidRequestException("size 必须在 1–100 之间");
        }
        long offset = (long) resolvedPage * resolvedSize;
        if (offset > MAX_OFFSET) {
            throw new InvalidRequestException("page 超出允许范围");
        }
        String filterRecording = null;
        if (recordingId != null && !recordingId.isBlank()) {
            filterRecording = requireUuid(recordingId, "recordingId 格式非法");
        }
        long total = repository.count(userId, filterRecording);
        List<WebContextRecord> items = total == 0 ? List.of()
                : repository.findPage(userId, filterRecording, (int) offset, resolvedSize);
        Map<String, LibraryRecordingRow> recordings = items.stream()
                .map(WebContextRecord::recordingId)
                .filter(id -> id != null)
                .distinct()
                .map(id -> libraryRepository.findDetail(userId, id).orElse(null))
                .filter(row -> row != null)
                .collect(Collectors.toMap(LibraryRecordingRow::recordingId, Function.identity(),
                        (left, right) -> left));
        List<WebContextView> views = items.stream()
                .map(item -> WebContextView.from(item, recordings.get(item.recordingId())))
                .toList();
        int totalPages = total == 0 ? 0 : (int) ((total + resolvedSize - 1) / resolvedSize);
        return new WebContextPage(views, resolvedPage, resolvedSize, total, totalPages);
    }

    public WebContextView get(String userId, String id) {
        String validatedId = requireUuid(id, "contextId 格式非法");
        WebContextRecord record = repository.findByIdAndUserId(validatedId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("网页上下文不存在"));
        return toView(userId, record);
    }

    @Transactional
    public WebContextView linkRecording(String userId, String contextId, String recordingId) {
        String validatedId = requireUuid(contextId, "contextId 格式非法");
        String validatedRecording = requireUuid(recordingId, "recordingId 格式非法");
        WebContextRecord record = repository.findByIdAndUserId(validatedId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("网页上下文不存在"));
        // 只能关联当前用户曲库中已有的 Recording，避免跨用户或伪造关联
        libraryRepository.findDetail(userId, validatedRecording)
                .orElseThrow(() -> new ResourceNotFoundException("曲目不存在"));
        if (record.recordingId() == null || !record.recordingId().equals(validatedRecording)) {
            repository.linkRecording(userId, validatedId, validatedRecording);
        }
        return toView(userId, repository.findByIdAndUserId(validatedId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("网页上下文不存在")));
    }

    @Transactional
    public WebContextView unlinkRecording(String userId, String contextId) {
        String validatedId = requireUuid(contextId, "contextId 格式非法");
        repository.findByIdAndUserId(validatedId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("网页上下文不存在"));
        repository.unlinkRecording(userId, validatedId);
        return toView(userId, repository.findByIdAndUserId(validatedId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("网页上下文不存在")));
    }

    public long count(String userId) {
        return repository.count(userId, null);
    }

    private WebContextView toView(String userId, WebContextRecord record) {
        LibraryRecordingRow row = record.recordingId() == null ? null
                : libraryRepository.findDetail(userId, record.recordingId()).orElse(null);
        return WebContextView.from(record, row);
    }

    private Validated validate(CreateCommand command) {
        String pageTitle = requireText(command.pageTitle(), "pageTitle", MAX_TITLE);
        String rawUrl = requireText(command.pageUrl(), "pageUrl", MAX_URL);
        URI uri = parseHttpUrl(rawUrl);
        String pageOrigin = originOf(uri);
        String videoTitle = optionalText(command.videoTitle(), "videoTitle", MAX_TITLE);
        Integer playback = command.playbackPositionMs();
        if (playback != null && (playback < 0 || playback > MAX_PLAYBACK_MS)) {
            throw new InvalidRequestException("playbackPositionMs 超出允许范围");
        }
        Instant now = clock.instant();
        Instant capturedAt = command.capturedAt() == null ? now : command.capturedAt();
        if (capturedAt.isAfter(now.plus(MAX_CLOCK_SKEW))) {
            throw new InvalidRequestException("capturedAt 不能晚于当前时间");
        }
        return new Validated(pageTitle, rawUrl, pageOrigin, videoTitle, playback, capturedAt);
    }

    private static URI parseHttpUrl(String raw) {
        URI uri;
        try {
            uri = new URI(raw);
        } catch (URISyntaxException e) {
            throw new InvalidRequestException("pageUrl 不是合法 URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ((!scheme.equals("http") && !scheme.equals("https")) || uri.getHost() == null
                || uri.getRawUserInfo() != null) {
            throw new InvalidRequestException("pageUrl 仅支持 http/https 且不能包含凭据");
        }
        return uri;
    }

    private static String originOf(URI uri) {
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        int port = uri.getPort();
        boolean defaultPort = (scheme.equals("http") && port == 80)
                || (scheme.equals("https") && port == 443);
        String origin = port > 0 && !defaultPort ? scheme + "://" + host + ":" + port : scheme + "://" + host;
        if (origin.length() > MAX_ORIGIN) {
            throw new InvalidRequestException("pageUrl 来源长度超限");
        }
        return origin;
    }

    private static String requireText(String raw, String field, int maxLength) {
        if (raw == null || raw.isBlank()) {
            throw new InvalidRequestException(field + " 不能为空");
        }
        String value = raw.trim();
        if (value.length() > maxLength) {
            throw new InvalidRequestException(field + " 长度不能超过 " + maxLength);
        }
        if (containsControl(value)) {
            throw new InvalidRequestException(field + " 包含非法控制字符");
        }
        return value;
    }

    private static String optionalText(String raw, String field, int maxLength) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return requireText(raw, field, maxLength);
    }

    private static boolean containsControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c < 0x20 && c != '\t' && c != '\n') || c == 0x7f) {
                return true;
            }
        }
        return false;
    }

    private static String requireUuid(String raw, String message) {
        if (raw == null || !UUID_PATTERN.matcher(raw).matches()) {
            throw new InvalidRequestException(message);
        }
        return raw;
    }

    public record CreateCommand(String clientContextId, String pageTitle, String pageUrl,
                                String videoTitle, Integer playbackPositionMs, Instant capturedAt) {
    }

    public record CreateResult(WebContextRecord record, boolean deduplicated) {
    }

    public record WebContextPage(List<WebContextView> items, int page, int size,
                                 long totalElements, int totalPages) {
    }

    public record WebContextView(String id,
                                 String pageTitle,
                                 String pageUrl,
                                 String pageOrigin,
                                 String videoTitle,
                                 Integer playbackPositionMs,
                                 Instant capturedAt,
                                 String recordingId,
                                 String recordingTitle,
                                 boolean favorite,
                                 Instant createdAt,
                                 Instant updatedAt) {

        public static WebContextView from(WebContextRecord record, LibraryRecordingRow row) {
            return new WebContextView(record.id(), record.pageTitle(), record.pageUrl(),
                    record.pageOrigin(), record.videoTitle(), record.playbackPositionMs(),
                    record.capturedAt(), record.recordingId(),
                    row == null ? null : row.recordingTitle(),
                    row != null && row.favorite(),
                    record.createdAt(), record.updatedAt());
        }
    }

    private record Validated(String pageTitle, String pageUrl, String pageOrigin,
                             String videoTitle, Integer playbackPositionMs, Instant capturedAt) {
    }
}
