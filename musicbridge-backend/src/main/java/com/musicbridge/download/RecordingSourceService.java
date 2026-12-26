package com.musicbridge.download;

import com.musicbridge.common.RequestContext;
import com.musicbridge.config.DownloadProperties;
import com.musicbridge.library.LibraryRecordingRow;
import com.musicbridge.library.LibraryRepository;
import com.musicbridge.preview.PreviewCompliance;
import com.musicbridge.provider.download.DownloadQuery;
import com.musicbridge.provider.download.DownloadSourceDescriptor;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.metadata.MetadataQuery;
import com.musicbridge.provider.dto.MetadataRecord;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.web.InvalidRequestException;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.time.Duration;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 曲库歌曲来源查询：汇总 DOWNLOAD / PREVIEW / STORE_PAGE / LOCAL_FILE 四类能力。
 * <p>下载来源通过 ProviderManager 统一调用；只有 Provider 明确确认许可且可下载的文件会签发
 * 短期 sourceId，第三方直链不离开后端。试听能力保持 M2 原有候选面板语义，不在此处绕过合规开关。</p>
 */
@Service
public class RecordingSourceService {

    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final int MAX_DOWNLOAD_CALLS = 8;
    private static final int MAX_DOWNLOAD_SWITCHES = 1;
    private static final int DEFAULT_RETRY_AFTER_SECONDS = 30;

    private final LibraryRepository libraryRepository;
    private final ProviderManager providerManager;
    private final PreviewCompliance previewCompliance;
    private final DownloadSourceStore sourceStore;
    private final DownloadProperties downloadProperties;
    private final Clock clock;

    public RecordingSourceService(LibraryRepository libraryRepository,
                                  ProviderManager providerManager,
                                  PreviewCompliance previewCompliance,
                                  DownloadSourceStore sourceStore,
                                  DownloadProperties downloadProperties,
                                  Clock clock) {
        this.libraryRepository = libraryRepository;
        this.providerManager = providerManager;
        this.previewCompliance = previewCompliance;
        this.sourceStore = sourceStore;
        this.downloadProperties = downloadProperties;
        this.clock = clock;
    }

    public RecordingSourcesResult sources(String userId, String recordingId) {
        if (recordingId == null || !UUID_PATTERN.matcher(recordingId).matches()) {
            throw new InvalidRequestException("recordingId 格式非法");
        }
        LibraryRecordingRow row = libraryRepository.findDetail(userId, recordingId)
                .orElseThrow(() -> new ResourceNotFoundException("曲目不存在"));

        List<RecordingSourcesResult.SourceCapabilityStatus> capabilities = new ArrayList<>();
        DownloadLookup download = lookupDownloads(userId, row);
        List<RecordingSourcesResult.PublicDownloadSource> publicSources = new ArrayList<>();
        for (Issued downloadSource : download.sources()) {
            publicSources.add(toPublic(downloadSource.sourceId(), downloadSource.descriptor()));
        }
        capabilities.add(new RecordingSourcesResult.SourceCapabilityStatus(
                "DOWNLOAD", !publicSources.isEmpty(),
                publicSources.isEmpty() ? download.reason() : null,
                publicSources.isEmpty() ? download.detail() : null, null));
        capabilities.add(previewCapability());
        capabilities.add(storePageCapability(userId, row));
        capabilities.add(new RecordingSourcesResult.SourceCapabilityStatus(
                "LOCAL_FILE", true, null,
                "本地文件由桌面端本地索引管理，本地路径不写入后端数据库", null));

        return new RecordingSourcesResult(recordingId, publicSources, !publicSources.isEmpty(),
                publicSources.isEmpty() ? download.reason() : null,
                publicSources.isEmpty() ? download.detail() : null,
                publicSources.isEmpty() ? download.retryAfterSeconds() : null,
                capabilities);
    }

    private RecordingSourcesResult.SourceCapabilityStatus previewCapability() {
        if (!previewCompliance.streamingAllowed()) {
            return new RecordingSourcesResult.SourceCapabilityStatus("PREVIEW", false,
                    "TERMS_UNVERIFIED", previewCompliance.unverifiedDetail(), null);
        }
        return new RecordingSourcesResult.SourceCapabilityStatus("PREVIEW", false,
                "PREVIEW_ONLY_IN_RECOGNITION",
                "试听由主界面底部播放器提供（需开启试听合规开关；本地导入歌曲直接播放本地文件），本页不将试听当作完整文件", null);
    }

    private RecordingSourcesResult.SourceCapabilityStatus storePageCapability(String userId,
                                                                              LibraryRecordingRow row) {
        if (!providerManager.hasAvailableMetadataProvider()) {
            return new RecordingSourcesResult.SourceCapabilityStatus("STORE_PAGE", false,
                    "PROVIDER_DISABLED", "未启用可用的元数据/商店 Provider", null);
        }
        try {
            MetadataQuery query = new MetadataQuery(null, null, null, row.recordingTitle(),
                    row.artists(), row.releaseCountry(), null);
            MetadataRecord record = providerManager.lookupMetadata(query,
                    RequestContext.withBudget(userId, 1, 0));
            String url = sanitizeStorePageUrl(record == null ? null : record.storePageUrl());
            if (url != null) {
                return new RecordingSourcesResult.SourceCapabilityStatus("STORE_PAGE", true,
                        null, "由元数据 Provider 返回的商店页面", url);
            }
            return new RecordingSourcesResult.SourceCapabilityStatus("STORE_PAGE", false,
                    "NO_STORE_PAGE", "未找到该歌曲的商店页面", null);
        } catch (ProviderException e) {
            if (e.errorCode() == com.musicbridge.provider.error.ProviderErrorCode.NO_MATCH) {
                return new RecordingSourcesResult.SourceCapabilityStatus("STORE_PAGE", false,
                        "NO_STORE_PAGE", "未找到该歌曲的商店页面", null);
            }
            if (e.errorCode() == com.musicbridge.provider.error.ProviderErrorCode.RATE_LIMITED
                    || e.errorCode() == com.musicbridge.provider.error.ProviderErrorCode.QUOTA_EXCEEDED) {
                return new RecordingSourcesResult.SourceCapabilityStatus("STORE_PAGE", false,
                        "UPSTREAM_LIMITED", "元数据来源限流", null);
            }
            return new RecordingSourcesResult.SourceCapabilityStatus("STORE_PAGE", false,
                    "PROVIDER_UNAVAILABLE", "元数据来源暂不可用", null);
        } catch (RuntimeException e) {
            return new RecordingSourcesResult.SourceCapabilityStatus("STORE_PAGE", false,
                    "PROVIDER_UNAVAILABLE", "元数据来源暂不可用", null);
        }
    }

    private DownloadLookup lookupDownloads(String userId, LibraryRecordingRow row) {
        if (!providerManager.hasAvailableDownloadProvider()) {
            sourceStore.clear(userId, row.recordingId());
            return new DownloadLookup(List.of(), "PROVIDER_DISABLED", "没有启用且配置完整的下载来源", null);
        }
        DownloadQuery query = new DownloadQuery(row.recordingTitle(), row.artists(),
                row.releaseTitle(), row.durationMs());
        List<DownloadSourceDescriptor> found;
        try {
            found = providerManager.searchDownloadSources(query,
                    RequestContext.withBudget(userId, MAX_DOWNLOAD_CALLS, MAX_DOWNLOAD_SWITCHES));
        } catch (ProviderException e) {
            sourceStore.clear(userId, row.recordingId());
            return switch (e.errorCode()) {
                case NO_MATCH -> new DownloadLookup(List.of(), "NO_DOWNLOAD_SOURCE",
                        "未找到明确允许完整下载且与歌曲匹配的来源", null);
                case RATE_LIMITED, QUOTA_EXCEEDED -> new DownloadLookup(List.of(), "UPSTREAM_LIMITED",
                        "下载来源限流，请稍后重试", retryAfterSeconds(e.retryAfter()));
                default -> new DownloadLookup(List.of(), "PROVIDER_UNAVAILABLE", "下载来源暂不可用", null);
            };
        } catch (RuntimeException e) {
            sourceStore.clear(userId, row.recordingId());
            return new DownloadLookup(List.of(), "PROVIDER_UNAVAILABLE", "下载来源暂不可用", null);
        }
        List<DownloadSourceDescriptor> usable = new ArrayList<>();
        List<String> deniedReasons = new ArrayList<>();
        for (DownloadSourceDescriptor descriptor : found == null ? List.<DownloadSourceDescriptor>of() : found) {
            if (descriptor == null) {
                continue;
            }
            if (isMockProvider(descriptor.providerId()) || !descriptor.usable()) {
                if (descriptor != null && !descriptor.downloadAllowed()) {
                    String reason = descriptor.unavailableReason();
                    if (reason != null && com.musicbridge.error.ErrorCatalog.isKnown(reason)) {
                        deniedReasons.add(reason);
                    } else {
                        deniedReasons.add("DOWNLOAD_NOT_ALLOWED");
                    }
                }
                continue;
            }
            usable.add(descriptor);
        }
        if (usable.isEmpty()) {
            sourceStore.clear(userId, row.recordingId());
            if (!deniedReasons.isEmpty()) {
                String reason = deniedReasons.get(0);
                return new DownloadLookup(List.of(), reason,
                        com.musicbridge.error.ErrorCatalog.messageOf(reason), null);
            }
            return new DownloadLookup(List.of(), "NO_DOWNLOAD_SOURCE",
                    "未找到明确允许完整下载且与歌曲匹配的来源", null);
        }
        List<DownloadSourceStore.IssuedSource> issued = sourceStore.putAll(userId, row.recordingId(), usable,
                clock, downloadProperties.getSourceTtl());
        List<Issued> result = new ArrayList<>();
        for (DownloadSourceStore.IssuedSource item : issued) {
            result.add(new Issued(item.sourceId(), item.descriptor()));
        }
        return new DownloadLookup(result, null, null, null);
    }

    private static RecordingSourcesResult.PublicDownloadSource toPublic(String sourceId,
                                                                        DownloadSourceDescriptor descriptor) {
        return new RecordingSourcesResult.PublicDownloadSource(
                sourceId, descriptor.providerId(), descriptor.providerName(), "DOWNLOAD",
                descriptor.title(), descriptor.artists(), descriptor.album(),
                descriptor.fileName(), descriptor.format(), descriptor.mimeType(), descriptor.sizeBytes(),
                descriptor.quality(), descriptor.license(), descriptor.licenseUrl(), descriptor.pageUrl());
    }

    private static String sanitizeStorePageUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        URI uri;
        try {
            uri = URI.create(raw.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null) {
            return null;
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (!host.equals("music.apple.com") && !host.equals("itunes.apple.com")) {
            return null;
        }
        return uri.toString();
    }

    private static boolean isMockProvider(String providerId) {
        return providerId != null && providerId.toLowerCase(Locale.ROOT).startsWith("mock-");
    }

    private static Integer retryAfterSeconds(Duration retryAfter) {
        if (retryAfter == null || retryAfter.isNegative() || retryAfter.isZero()) {
            return DEFAULT_RETRY_AFTER_SECONDS;
        }
        return (int) Math.max(1, retryAfter.toSeconds());
    }

    private record Issued(String sourceId, DownloadSourceDescriptor descriptor) {
    }

    private record DownloadLookup(List<Issued> sources, String reason, String detail,
                                  Integer retryAfterSeconds) {
    }
}
