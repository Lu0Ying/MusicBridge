package com.musicbridge.metadata.fusion;

import java.util.List;
import java.util.Map;

/**
 * 融合结果：一份可信元数据 + 字段来源 + 冲突清单 + 封面候选。
 * <p>{@code provenance} 的键与 {@link FusedMetadata} 的字段名一致（camelCase），
 * 值固定为 {@code MUSICBRAINZ} / {@code ITUNES} / {@code RECOGNITION_CANDIDATE}。</p>
 * <p>{@code confidence} 在 UNMATCHED 时为 null（契约要求"未匹配不编造置信度"）。</p>
 */
public record FusionResult(MatchStatus matchStatus,
                           Double confidence,
                           FusedMetadata metadata,
                           Map<String, String> provenance,
                           List<FusionConflict> conflicts,
                           List<FusedCover> covers) {

    public FusionResult {
        provenance = provenance == null ? Map.of() : Map.copyOf(provenance);
        conflicts = conflicts == null ? List.of() : List.copyOf(conflicts);
        covers = covers == null ? List.of() : List.copyOf(covers);
    }

    public boolean matched() {
        return matchStatus != MatchStatus.UNMATCHED;
    }
}
