package com.musicbridge.metadata.fusion;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 识别候选自带的元数据（融合的输入基线）。
 * <p>它永远是"原始识别结果"的载体：外部补全全部失败时，enrich 必须还能返回这一份数据，
 * 因此这里不允许为空必填，也不允许编造默认值。</p>
 */
public record CandidateMetadata(String title,
                                List<String> artists,
                                String album,
                                Integer durationMs,
                                LocalDate releaseDate,
                                Map<String, String> externalIds) {

    public CandidateMetadata {
        artists = artists == null ? List.of() : List.copyOf(artists);
        externalIds = externalIds == null ? Map.of() : Map.copyOf(externalIds);
    }

    /** 候选携带的 ISRC（大小写不敏感比较时请先归一） */
    public String isrc() {
        return externalIds.get("ISRC");
    }

    /** 候选携带的外部标识（当前 AudD 只提供 ITUNES_ID/SPOTIFY_ID/DEEZER_ID/ISRC，没有 MBID） */
    public String externalId(String type) {
        return externalIds.get(type);
    }
}
