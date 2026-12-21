package com.musicbridge.provider.itunes;

import com.musicbridge.common.RequestContext;
import com.musicbridge.metadata.MetadataText;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.dto.MetadataRecord;
import com.musicbridge.provider.dto.RecordingDTO;
import com.musicbridge.provider.dto.ReleaseDTO;
import com.musicbridge.provider.dto.SourceRef;
import com.musicbridge.provider.dto.VersionType;
import com.musicbridge.provider.health.ProviderConfigStatus;
import com.musicbridge.provider.health.ProviderHealth;
import com.musicbridge.provider.metadata.MetadataProvider;
import com.musicbridge.provider.metadata.MetadataQuery;
import com.musicbridge.provider.preview.PreviewDescriptor;
import com.musicbridge.provider.preview.PreviewProvider;
import com.musicbridge.provider.preview.PreviewQuery;
import com.musicbridge.provider.preview.PreviewUnavailableReason;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * iTunes Search API 适配器：同时提供元数据（含封面直链）与试听描述符。
 * <p>地区严格按 TW → HK → US 逐个尝试，命中后把真实地区回传；
 * 单地区 0 条只表示"该地区商店没有"，继续下一个地区，绝不当成"歌曲不存在"。</p>
 * <p>只保存直链，不下载/不缓存 Promo Content（封面与试听）；Apple 条款见 {@code ITUNES_PROMO_TERMS.md}。</p>
 */
@Component
public class ItunesProvider implements MetadataProvider, PreviewProvider {

    public static final String PROVIDER_ID = "itunes";
    /** 地区回退顺序：华语覆盖优先，其次港区，最后美区兜底 */
    static final List<String> REGION_ORDER = List.of("TW", "HK", "US");
    private static final int SEARCH_LIMIT = 5;
    private static final int PREVIEW_SECONDS = 30;

    private final ItunesApiClient apiClient;
    private final Clock clock;

    public ItunesProvider(ItunesApiClient apiClient, Clock clock) {
        this.apiClient = apiClient;
        this.clock = clock;
    }

    @Override
    public String id() {
        return PROVIDER_ID;
    }

    /**
     * 主能力声明为 METADATA；试听能力由 {@code PreviewProvider} 接口体现，
     * 由 ProviderRegistry 单独放行（同一上游共用一份配置、限流与熔断）。
     */
    @Override
    public ProviderCapability capability() {
        return ProviderCapability.METADATA;
    }

    @Override
    public MetadataRecord lookup(MetadataQuery query, RequestContext ctx) {
        Hit hit = findTrack(query == null ? null : query.title(),
                query == null ? List.of() : query.artists());
        return hit == null ? empty() : toMetadataRecord(hit);
    }

    @Override
    public PreviewDescriptor describe(PreviewQuery query, RequestContext ctx) {
        Hit hit = findTrack(query == null ? null : query.title(),
                query == null ? List.of() : query.artists());
        if (hit == null) {
            return PreviewDescriptor.unavailable(PreviewUnavailableReason.REGION_NOT_SUPPORTED,
                    "ITUNES_NO_RESULT_IN_" + String.join("_", REGION_ORDER));
        }
        String previewUrl = hit.track().previewUrl();
        if (previewUrl == null || previewUrl.isBlank()) {
            return PreviewDescriptor.unavailable(PreviewUnavailableReason.NO_PREVIEW_FOUND,
                    "ITUNES_PREVIEW_URL_ABSENT").withRegion(hit.region());
        }
        return PreviewDescriptor.available(previewUrl, hit.region(), PREVIEW_SECONDS, "audio/mp4");
    }

    private Hit findTrack(String title, List<String> artists) {
        if (title == null || title.isBlank()) {
            return null;
        }
        String term = buildTerm(title, artists);
        for (String region : REGION_ORDER) {
            List<ItunesTrack> tracks = apiClient.search(term, region, SEARCH_LIMIT);
            ItunesTrack best = pick(tracks, title);
            if (best != null) {
                return new Hit(best, region);
            }
        }
        return null;
    }

    /**
     * 先找标题归一后相等的曲目；没有则退回首条，让融合层用艺人/时长做最终仲裁。
     * <p>即使返回的是"错的那首"，也不会被直接采信——融合层 S2 必须艺人一致才会 MATCHED。</p>
     */
    private ItunesTrack pick(List<ItunesTrack> tracks, String title) {
        if (tracks == null || tracks.isEmpty()) {
            return null;
        }
        for (ItunesTrack track : tracks) {
            if (MetadataText.sameTitle(track.trackName(), title)) {
                return track;
            }
        }
        return tracks.get(0);
    }

    private String buildTerm(String title, List<String> artists) {
        String artist = artists == null ? null : artists.stream()
                .filter(value -> value != null && !value.isBlank())
                .findFirst().orElse(null);
        return artist == null ? title.trim() : title.trim() + " " + artist.trim();
    }

    private MetadataRecord toMetadataRecord(Hit hit) {
        ItunesTrack track = hit.track();
        Map<String, String> externalIds = new LinkedHashMap<>();
        if (track.trackId() != null) {
            externalIds.put("ITUNES_ID", track.trackId());
        }
        RecordingDTO recording = new RecordingDTO(null, track.trackName(),
                track.artistName() == null ? List.of() : List.of(track.artistName()),
                externalIds,
                track.durationMs() == null ? null : Duration.ofMillis(track.durationMs()),
                track.releaseDate(), VersionType.ORIGINAL, null);
        List<ReleaseDTO> releases = track.collectionName() == null || track.collectionName().isBlank()
                ? List.of()
                : List.of(new ReleaseDTO(null, track.collectionName(), track.releaseDate(),
                        track.country(), "official", null));
        String cover = upscaleArtwork(track.artworkUrl100());
        SourceRef source = new SourceRef(PROVIDER_ID, track.trackId(), "APPLE_PROMO_CONTENT", clock.instant());
        return new MetadataRecord(null, recording, releases, List.of(),
                cover == null ? List.of() : List.of(cover), null, source, storePage(track.trackViewUrl()));
    }

    /**
     * Apple 商店页直链（trackViewUrl）。
     * <p>只接受 https 形式；取不到或格式异常一律返回 null，让客户端回退到搜索页，
     * 不允许后端拼地址或补造曲目页。</p>
     */
    private String storePage(String trackViewUrl) {
        if (trackViewUrl == null || trackViewUrl.isBlank()) {
            return null;
        }
        String trimmed = trackViewUrl.trim();
        return trimmed.startsWith("https://") ? trimmed : null;
    }

    /** artworkUrl100 的尺寸段可替换为更大尺寸；取不到时保留原值，不臆造地址 */
    private String upscaleArtwork(String artworkUrl100) {
        if (artworkUrl100 == null || artworkUrl100.isBlank()) {
            return null;
        }
        return artworkUrl100.replace("100x100bb", "600x600bb").replace("100x100", "600x600");
    }

    private MetadataRecord empty() {
        return new MetadataRecord(null, null, List.of(), List.of(), List.of(), null,
                new SourceRef(PROVIDER_ID, null, "APPLE_PROMO_CONTENT", clock.instant()));
    }

    @Override
    public ProviderConfigStatus checkConfig() {
        return ProviderConfigStatus.ok();
    }

    @Override
    public ProviderHealth probeHealth() {
        return ProviderHealth.ok("iTunes 只读接口，不参与主动探测");
    }

    private record Hit(ItunesTrack track, String region) {
    }
}
