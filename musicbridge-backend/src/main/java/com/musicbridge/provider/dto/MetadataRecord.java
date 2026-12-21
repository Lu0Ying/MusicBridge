package com.musicbridge.provider.dto;

import java.util.List;

/**
 * 四层元数据聚合结果。
 * <p>{@code storePageUrl} 是"该录音在来源商店的页面"，目前只有 iTunes 提供（Apple Promo Content
 * 条件要求展示对应的 Apple 商店页面）。取不到时必须是 null，不得拼一个搜索页冒充精确曲目页。</p>
 */
public record MetadataRecord(WorkDTO work,
                             RecordingDTO recording,
                             List<ReleaseDTO> releases,
                             List<ReleaseTrackDTO> releaseTracks,
                             List<String> coverUrls,
                             Double confidence,
                             SourceRef source,
                             String storePageUrl) {

    public MetadataRecord {
        releases = releases == null ? List.of() : List.copyOf(releases);
        releaseTracks = releaseTracks == null ? List.of() : List.copyOf(releaseTracks);
        coverUrls = coverUrls == null ? List.of() : List.copyOf(coverUrls);
    }

    /** 无来源商店页时的便捷构造：storePageUrl 显式为 null，不补造地址 */
    public MetadataRecord(WorkDTO work,
                          RecordingDTO recording,
                          List<ReleaseDTO> releases,
                          List<ReleaseTrackDTO> releaseTracks,
                          List<String> coverUrls,
                          Double confidence,
                          SourceRef source) {
        this(work, recording, releases, releaseTracks, coverUrls, confidence, source, null);
    }

    /** 是否包含可用的元数据（用于 NO_MATCH 判定） */
    public boolean hasMatch() {
        return (recording != null && recording.title() != null && !recording.title().isBlank())
                || (work != null && work.title() != null && !work.title().isBlank());
    }
}
