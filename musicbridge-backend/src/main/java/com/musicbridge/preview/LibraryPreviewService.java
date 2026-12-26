package com.musicbridge.preview;

import com.musicbridge.common.RequestContext;
import com.musicbridge.library.LibraryRecordingRow;
import com.musicbridge.library.LibraryRepository;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.preview.PreviewDescriptor;
import com.musicbridge.provider.preview.PreviewQuery;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.web.InvalidRequestException;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * 曲库歌曲的在线试听能力：与识别候选试听共用同一套合规开关、Provider 仲裁、
 * 描述符短期存储与上游探测，只是引用键从 candidateId 换成 recordingId。
 * <p>查询条件只取曲库记录本身的标题/艺人/专辑/时长与 ISRC，不接收客户端传入的任何 URL；
 * 本地导入歌曲没有在线试听，直接返回 {@code LOCAL_FILE_ONLY}。</p>
 */
@Service
public class LibraryPreviewService {

    /** 同一 store 中与候选键区分，避免与 candidateId 空间混用 */
    public static final String STORE_KEY_PREFIX = "library-recording:";
    static final String SOURCE = "ITUNES";
    private static final String LOCAL_IMPORT_SOURCE = "LOCAL_IMPORT";
    private static final int MAX_EXTERNAL_CALLS = 2;
    private static final int MAX_SWITCHES = 1;
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final LibraryRepository libraryRepository;
    private final ProviderManager providerManager;
    private final PreviewDescriptorStore store;
    private final PreviewCompliance compliance;
    private final PreviewUpstreamClient upstreamClient;

    public LibraryPreviewService(LibraryRepository libraryRepository,
                                 ProviderManager providerManager,
                                 PreviewDescriptorStore store,
                                 PreviewCompliance compliance,
                                 PreviewUpstreamClient upstreamClient) {
        this.libraryRepository = libraryRepository;
        this.providerManager = providerManager;
        this.store = store;
        this.compliance = compliance;
        this.upstreamClient = upstreamClient;
    }

    public PreviewAvailability describe(String userId, String recordingId) {
        LibraryRecordingRow row = requireOwnedRecording(userId, recordingId);

        if (LOCAL_IMPORT_SOURCE.equals(row.source())) {
            return PreviewAvailability.unavailable("LOCAL_FILE_ONLY",
                    "本地导入歌曲请直接播放本地音频文件", null);
        }
        // 合规能力优先于任何上游调用：条件未确认时不查、不缓存、不代理
        if (!compliance.streamingAllowed()) {
            return PreviewAvailability.unavailable("TERMS_UNVERIFIED", compliance.unverifiedDetail(), null);
        }

        String storeKey = STORE_KEY_PREFIX + recordingId;
        StoredPreview stored = store.find(storeKey).orElse(null);
        if (stored != null) {
            return streaming(stored, recordingId);
        }

        Map<String, String> externalIds = libraryRepository
                .findExternalIds(java.util.List.of(recordingId))
                .getOrDefault(recordingId, Map.of());
        PreviewQuery query = new PreviewQuery(row.recordingTitle(), row.artists(), row.releaseTitle(),
                row.durationMs(), externalIds.get("ISRC"));
        PreviewDescriptor descriptor;
        try {
            descriptor = providerManager.describePreview(query,
                    RequestContext.withTask(recordingId, userId, MAX_EXTERNAL_CALLS, MAX_SWITCHES));
        } catch (ProviderException e) {
            return PreviewService.fromFailure(e);
        }

        if (!descriptor.available()) {
            String reason = descriptor.reason() == null ? "NO_PREVIEW_FOUND" : descriptor.reason().name();
            return PreviewAvailability.unavailable(reason, descriptor.detail(), null);
        }
        if (!upstreamClient.probe(descriptor.sourceUrl())) {
            return PreviewAvailability.unavailable("PROVIDER_UNREACHABLE", "试听直链 GET 探测失败", null);
        }

        store.put(storeKey, descriptor);
        StoredPreview persisted = store.find(storeKey).orElseThrow();
        return streaming(persisted, recordingId);
    }

    private PreviewAvailability streaming(StoredPreview stored, String recordingId) {
        PreviewDescriptor descriptor = stored.descriptor();
        String streamUrl = "/api/v1/library/recordings/" + recordingId + "/preview/stream";
        return PreviewAvailability.streaming(SOURCE, descriptor.region(), descriptor.durationSeconds(),
                descriptor.mimeType(), streamUrl, stored.expiresAt());
    }

    private LibraryRecordingRow requireOwnedRecording(String userId, String recordingId) {
        if (recordingId == null || !UUID_PATTERN.matcher(recordingId).matches()) {
            throw new InvalidRequestException("recordingId 格式非法");
        }
        return libraryRepository.findDetail(userId, recordingId)
                .orElseThrow(() -> new ResourceNotFoundException("曲目不存在"));
    }
}
