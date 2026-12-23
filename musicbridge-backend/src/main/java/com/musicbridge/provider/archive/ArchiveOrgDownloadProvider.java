package com.musicbridge.provider.archive;

import com.musicbridge.common.RequestContext;
import com.musicbridge.config.DownloadProperties;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.metadata.MetadataText;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.download.DownloadProvider;
import com.musicbridge.provider.download.DownloadQuery;
import com.musicbridge.provider.download.DownloadSourceDescriptor;
import com.musicbridge.provider.health.ProviderConfigStatus;
import com.musicbridge.provider.health.ProviderHealth;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Internet Archive 合法完整音频提供者。
 * <p>只有同时满足以下条件才返回可下载来源：
 * 1) 条目声明了可识别的 Creative Commons / 公有领域许可；
 * 2) 条目不是受限访问条目，目标文件不是 private 且大小在上限内；
 * 3) 标题归一相等，且库中艺人存在时与条目 creator 有交集；
 * 4) 文件扩展名属于受支持音频格式，拒绝 HTML/图片/元数据文件。</p>
 * <p>不提供任何试听片段或商店页冒充完整文件；找不到合规文件时返回空列表。</p>
 */
@Component
public class ArchiveOrgDownloadProvider implements DownloadProvider {

    public static final String PROVIDER_ID = "archiveorg";
    private static final String PROVIDER_NAME = "Internet Archive";
    private static final int SEARCH_ROWS = 8;
    private static final int MAX_ITEMS_TO_INSPECT = 4;
    private static final int MAX_SOURCES = 3;
    private static final String DEFAULT_BASE_URL = "https://archive.org";

    private static final Map<String, AudioType> TYPES = Map.of(
            "mp3", new AudioType("MP3", "audio/mpeg", "MP3 有损音频", 3),
            "flac", new AudioType("FLAC", "audio/flac", "FLAC 无损音频", 5),
            "wav", new AudioType("WAV", "audio/wav", "WAV 无损音频", 4),
            "ogg", new AudioType("OGG", "audio/ogg", "Ogg 音频", 1),
            "oga", new AudioType("OGG", "audio/ogg", "Ogg 音频", 1),
            "m4a", new AudioType("M4A", "audio/mp4", "M4A 音频", 2));

    private final ArchiveOrgApiClient apiClient;
    private final String baseUrl;
    private final long maxFileBytes;

    public ArchiveOrgDownloadProvider(ArchiveOrgApiClient apiClient,
                                      ProviderProperties providerProperties,
                                      DownloadProperties downloadProperties) {
        this.apiClient = apiClient;
        this.baseUrl = trimTrailingSlash(resolveBaseUrl(providerProperties));
        this.maxFileBytes = downloadProperties == null ? 314_572_800L
                : Math.max(1, downloadProperties.getMaxFileBytes());
    }

    private static String resolveBaseUrl(ProviderProperties properties) {
        String configured = properties == null ? null : properties.settingFor(PROVIDER_ID).getBaseUrl();
        String base = configured == null || configured.isBlank() ? DEFAULT_BASE_URL : configured.trim();
        return base;
    }

    @Override
    public String id() {
        return PROVIDER_ID;
    }

    @Override
    public ProviderCapability capability() {
        return ProviderCapability.DOWNLOAD;
    }

    @Override
    public List<DownloadSourceDescriptor> search(DownloadQuery query, RequestContext ctx) {
        if (query == null || query.title() == null || query.title().isBlank()) {
            return List.of();
        }
        List<ArchiveOrgSearchHit> hits = apiClient.search(query.title(), SEARCH_ROWS);
        List<DownloadSourceDescriptor> result = new ArrayList<>();
        List<DownloadSourceDescriptor> denied = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int inspected = 0;
        for (ArchiveOrgSearchHit hit : hits) {
            if (inspected >= MAX_ITEMS_TO_INSPECT || result.size() >= MAX_SOURCES) {
                break;
            }
            if (hit == null || hit.identifier() == null || hit.identifier().isBlank()) {
                continue;
            }
            if (!MetadataText.sameTitle(hit.title(), query.title())) {
                addDenied(denied, "SOURCE_MISMATCH");
                continue;
            }
            if (!licenseLabel(hit.licenseUrl()).isPresent()) {
                addDenied(denied, "LICENSE_NOT_ALLOWED");
                continue;
            }
            inspected++;
            Optional<ArchiveOrgItem> metadataOpt;
            try {
                metadataOpt = apiClient.metadata(hit.identifier());
            } catch (RuntimeException e) {
                // 单个条目的元数据失败不影响其余候选；网络/限流异常继续上抛交给统一治理
                if (e instanceof com.musicbridge.provider.error.ProviderException providerException
                        && providerException.errorCode()
                        != com.musicbridge.provider.error.ProviderErrorCode.NO_MATCH) {
                    throw providerException;
                }
                continue;
            }
            if (metadataOpt.isEmpty()) {
                continue;
            }
            ArchiveOrgItem item = metadataOpt.get();
            if (item.accessRestricted()) {
                addDenied(denied, "SOURCE_ACCESS_RESTRICTED");
                continue;
            }
            if (item.title() != null && !MetadataText.sameTitle(item.title(), query.title())) {
                addDenied(denied, "SOURCE_MISMATCH");
                continue;
            }
            Optional<LicenseInfo> license = licenseLabel(item.licenseUrl() != null
                    && !item.licenseUrl().isBlank() ? item.licenseUrl() : hit.licenseUrl());
            if (license.isEmpty()) {
                addDenied(denied, "LICENSE_NOT_ALLOWED");
                continue;
            }
            List<String> creators = item.creators().isEmpty() ? hit.creators() : item.creators();
            if (!artistMatches(query.artists(), creators)) {
                addDenied(denied, "SOURCE_MISMATCH");
                continue;
            }
            CandidateFile file = pickFile(item);
            if (file == null) {
                addDenied(denied, "UNSUPPORTED_FORMAT");
                continue;
            }
            String sourceKey = item.identifier() + "/" + file.file().name();
            if (sourceKey.length() > 255 || !seen.add(sourceKey)) {
                continue;
            }
            String sourceUrl = downloadUrl(item.identifier(), file.file().name());
            String pageUrl = pageUrl(item.identifier());
            result.add(new DownloadSourceDescriptor(
                    PROVIDER_ID, PROVIDER_NAME, sourceKey,
                    item.title() == null || item.title().isBlank() ? query.title().trim() : item.title().trim(),
                    creators.isEmpty() ? query.artists() : creators,
                    query.album(), file.file().name(), file.type().format(), file.type().mimeType(),
                    file.file().size(), file.type().quality(), license.get().label(), license.get().url(),
                    pageUrl, sourceUrl, true, null));
        }
        result.sort(Comparator.comparingInt((DownloadSourceDescriptor item) -> formatRank(item.format()))
                .thenComparing(DownloadSourceDescriptor::fileName));
        if (!result.isEmpty()) {
            return result.size() > MAX_SOURCES ? List.copyOf(result.subList(0, MAX_SOURCES)) : List.copyOf(result);
        }
        return List.copyOf(denied);
    }

    private static void addDenied(List<DownloadSourceDescriptor> denied, String reason) {
        if (denied.size() >= 3 || denied.stream().anyMatch(item -> reason.equals(item.unavailableReason()))) {
            return;
        }
        denied.add(DownloadSourceDescriptor.denied(PROVIDER_ID, PROVIDER_NAME, reason));
    }

    private boolean artistMatches(List<String> queryArtists, List<String> creators) {
        if (queryArtists == null || queryArtists.isEmpty()) {
            return true;
        }
        return creators != null && !creators.isEmpty() && MetadataText.artistOverlap(queryArtists, creators);
    }

    private CandidateFile pickFile(ArchiveOrgItem item) {
        CandidateFile best = null;
        for (ArchiveOrgFile file : item.files()) {
            if (file == null || file.privateFile() || !safeFileName(file.name())) {
                continue;
            }
            if (file.size() == null || file.size() <= 0 || file.size() > maxFileBytes) {
                continue;
            }
            String ext = extensionOf(file.name());
            AudioType type = ext == null ? null : TYPES.get(ext);
            if (type == null) {
                continue;
            }
            boolean original = file.source() == null || "original".equalsIgnoreCase(file.source());
            int score = type.rank() * 10 + (original ? 5 : 0);
            CandidateFile candidate = new CandidateFile(file, type, score);
            if (best == null || candidate.score() > best.score()
                    || (candidate.score() == best.score() && candidate.file().size() < best.file().size())) {
                best = candidate;
            }
        }
        return best;
    }

    private static boolean safeFileName(String name) {
        if (name == null || name.isBlank() || name.length() > 200) {
            return false;
        }
        if (name.contains("/") || name.contains("\\") || name.contains("..") || name.indexOf('\0') >= 0) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return !(lower.endsWith(".xml") || lower.endsWith(".json") || lower.endsWith(".txt")
                || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")
                || lower.endsWith(".gif") || lower.endsWith(".m3u") || lower.endsWith(".pdf"));
    }

    private static String extensionOf(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return null;
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    static Optional<LicenseInfo> licenseLabel(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return Optional.empty();
        }
        String normalized = rawUrl.trim();
        if (normalized.startsWith("http://")) {
            normalized = "https://" + normalized.substring("http://".length());
        }
        URI uri;
        try {
            uri = URI.create(normalized);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            return Optional.empty();
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!host.equals("creativecommons.org") && !host.equals("www.creativecommons.org")) {
            return Optional.empty();
        }
        String path = uri.getPath() == null ? "" : uri.getPath();
        if (!path.startsWith("/licenses/") && !path.startsWith("/publicdomain/")) {
            return Optional.empty();
        }
        String[] parts = path.split("/");
        String label = "Creative Commons 许可";
        if (path.startsWith("/licenses/") && parts.length >= 3) {
            String code = parts[2].toLowerCase(Locale.ROOT);
            if (!Set.of("by", "by-sa", "by-nc", "by-nc-sa", "by-nd", "by-nc-nd").contains(code)) {
                return Optional.empty();
            }
            String version = parts.length >= 4 && parts[3].matches("\\d+(?:\\.\\d+)?") ? " " + parts[3] : "";
            label = "CC " + code.toUpperCase(Locale.ROOT).replace('-', '-') + version;
        } else if (path.startsWith("/publicdomain/zero/") || path.equals("/publicdomain/zero")) {
            label = "CC0 公有领域贡献";
        } else if (path.startsWith("/publicdomain/mark/") || path.equals("/publicdomain/mark")) {
            label = "Public Domain Mark";
        } else {
            return Optional.empty();
        }
        return Optional.of(new LicenseInfo(label, normalized));
    }

    private String downloadUrl(String identifier, String fileName) {
        return UriComponentsBuilder.fromUriString(baseUrl)
                .pathSegment("download", identifier, fileName)
                .build()
                .encode()
                .toUriString();
    }

    private String pageUrl(String identifier) {
        return UriComponentsBuilder.fromUriString(baseUrl)
                .pathSegment("details", identifier)
                .build()
                .encode()
                .toUriString();
    }

    private static int formatRank(String format) {
        if (format == null) {
            return 0;
        }
        for (AudioType type : TYPES.values()) {
            if (type.format().equals(format)) {
                return -type.rank();
            }
        }
        return 0;
    }

    private static String trimTrailingSlash(String value) {
        String trimmed = value == null ? "" : value.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    @Override
    public ProviderConfigStatus checkConfig() {
        return ProviderConfigStatus.ok();
    }

    @Override
    public ProviderHealth probeHealth() {
        return ProviderHealth.ok("Internet Archive 只读公开接口，不参与主动探测");
    }

    private record LicenseInfo(String label, String url) {
    }

    private record AudioType(String format, String mimeType, String quality, int rank) {
    }

    private record CandidateFile(ArchiveOrgFile file, AudioType type, int score) {
    }
}
