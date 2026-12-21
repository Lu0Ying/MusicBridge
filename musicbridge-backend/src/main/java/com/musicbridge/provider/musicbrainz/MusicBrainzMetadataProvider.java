package com.musicbridge.provider.musicbrainz;

import com.musicbridge.common.RequestContext;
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
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MusicBrainz 元数据适配器：HTTP 响应 → 四层 DTO 的规范化映射。
 * <p>只做映射，不做匹配判定（是否"就是这首歌"由融合层按 S1/S2 规则判断），
 * 也不做重试/降级/记账（由 ProviderManager 统一负责）。</p>
 * <p>每次 lookup 只发一次上游请求：MB 限流约 1 req/s，禁止为补一个字段追加请求。</p>
 */
@Component
public class MusicBrainzMetadataProvider implements MetadataProvider {

    public static final String PROVIDER_ID = "musicbrainz";
    /** Cover Art Archive 的正式读取入口；是否真的可达由封面链路在取图时验证，不在此假定 */
    static final String COVER_ART_ARCHIVE_BASE = "https://coverartarchive.org";

    private final MusicBrainzApiClient apiClient;
    private final Clock clock;

    public MusicBrainzMetadataProvider(MusicBrainzApiClient apiClient, Clock clock) {
        this.apiClient = apiClient;
        this.clock = clock;
    }

    @Override
    public String id() {
        return PROVIDER_ID;
    }

    @Override
    public ProviderCapability capability() {
        return ProviderCapability.METADATA;
    }

    @Override
    public MetadataRecord lookup(MetadataQuery query, RequestContext ctx) {
        MusicBrainzRecording recording = findRecording(query);
        if (recording == null) {
            return empty();
        }
        return toMetadataRecord(recording);
    }

    private MusicBrainzRecording findRecording(MetadataQuery query) {
        if (query == null) {
            return null;
        }
        if (notBlank(query.recordingMbid())) {
            return apiClient.fetchRecordingByMbid(query.recordingMbid());
        }
        if (notBlank(query.isrc())) {
            return apiClient.searchRecordingByIsrc(query.isrc());
        }
        if (notBlank(query.title())) {
            return apiClient.searchRecording(query.title(), query.artists());
        }
        return null;
    }

    private MetadataRecord toMetadataRecord(MusicBrainzRecording recording) {
        MusicBrainzReleaseRef primary = pickPrimaryRelease(recording.releases());
        // 代表发行排在最前：融合层用 releases[0] 作为"专辑"展示，顺序必须与 firstReleaseDate 一致
        List<ReleaseDTO> releases = new ArrayList<>();
        if (primary != null) {
            releases.add(toReleaseDto(primary));
        }
        for (MusicBrainzReleaseRef ref : recording.releases()) {
            if (ref != primary) {
                releases.add(toReleaseDto(ref));
            }
        }
        LocalDate firstReleaseDate = primary == null ? null : primary.date();

        Map<String, String> externalIds = new LinkedHashMap<>();
        if (!recording.isrcs().isEmpty()) {
            externalIds.put("ISRC", recording.isrcs().get(0));
        }
        RecordingDTO dto = new RecordingDTO(recording.mbid(), recording.title(), recording.artists(),
                externalIds,
                recording.lengthMs() == null ? null : Duration.ofMillis(recording.lengthMs()),
                firstReleaseDate, VersionType.ORIGINAL, null);

        List<String> coverUrls = new ArrayList<>();
        // 只有上游明确 artwork=true 且能定位到 release 时才登记 CAA 地址；
        // 未给标记（null）不得当成"有封面"，否则会把猜测写进响应
        if (primary != null && primary.hasCoverArt() && notBlank(primary.mbid())) {
            coverUrls.add(COVER_ART_ARCHIVE_BASE + "/release/" + primary.mbid() + "/front-500");
        }

        SourceRef source = new SourceRef(PROVIDER_ID, recording.mbid(), "CC0", clock.instant());
        return new MetadataRecord(null, dto, releases, List.of(), coverUrls, null, source);
    }

    private ReleaseDTO toReleaseDto(MusicBrainzReleaseRef ref) {
        return new ReleaseDTO(ref.mbid(), ref.title(), ref.date(), ref.country(),
                ref.status(), ref.mediumFormat());
    }

    /**
     * 选定"代表发行"：优先 Official 且有日期的最早一条；日期缺失的排在最后，不参与 firstReleaseDate。
     */
    private MusicBrainzReleaseRef pickPrimaryRelease(List<MusicBrainzReleaseRef> releases) {
        return releases.stream()
                .filter(ref -> notBlank(ref.mbid()))
                .sorted(Comparator
                        .comparing((MusicBrainzReleaseRef ref) -> "Official".equalsIgnoreCase(ref.status()) ? 0 : 1)
                        .thenComparing(MusicBrainzReleaseRef::date,
                                Comparator.nullsLast(Comparator.naturalOrder())))
                .findFirst()
                .orElse(null);
    }

    private MetadataRecord empty() {
        return new MetadataRecord(null, null, List.of(), List.of(), List.of(), null,
                new SourceRef(PROVIDER_ID, null, "CC0", clock.instant()));
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    @Override
    public ProviderConfigStatus checkConfig() {
        return ProviderConfigStatus.ok();
    }

    @Override
    public ProviderHealth probeHealth() {
        return ProviderHealth.ok("MusicBrainz 只读接口，不参与主动探测");
    }
}
