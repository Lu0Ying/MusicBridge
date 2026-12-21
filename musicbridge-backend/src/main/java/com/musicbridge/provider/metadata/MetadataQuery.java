package com.musicbridge.provider.metadata;

import java.util.List;

/**
 * 元数据查询条件。适配器按可用字段构造查询，不要求所有字段齐全。
 * <p>{@code isrc} 是 M2 新增的可靠标识符入口：AudD 不返回 MBID，但会返回 ISRC，
 * 因此 S1 匹配以 ISRC 直查为主（见 M2 任务拆解 R4）。</p>
 */
public record MetadataQuery(String recordingMbid,
                            String workMbid,
                            String releaseMbid,
                            String title,
                            List<String> artists,
                            String country,
                            String isrc) {

    public MetadataQuery {
        artists = artists == null ? List.of() : List.copyOf(artists);
    }

    public static MetadataQuery byRecordingMbid(String recordingMbid) {
        return new MetadataQuery(recordingMbid, null, null, null, List.of(), null, null);
    }

    public static MetadataQuery byIsrc(String isrc) {
        return new MetadataQuery(null, null, null, null, List.of(), null, isrc);
    }

    public static MetadataQuery byTitle(String title, List<String> artists, String country) {
        return new MetadataQuery(null, null, null, title, artists, country, null);
    }
}
