package com.musicbridge.metadata.fusion;

import com.musicbridge.metadata.MetadataText;
import com.musicbridge.provider.dto.MetadataRecord;
import com.musicbridge.provider.dto.RecordingDTO;
import com.musicbridge.provider.dto.ReleaseDTO;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 多源元数据融合与冲突仲裁。
 * <p>刻意做成纯函数式组件（无 IO、无状态、无规则引擎），便于用固定样本证明每条规则：</p>
 * <ul>
 *   <li>S1：ISRC / MBID 等可靠标识符命中 → MATCHED 0.95</li>
 *   <li>S2：标题归一相等 + 艺人交集 + 时长差 ≤ 5s → PARTIAL 0.75</li>
 *   <li>S3：不满足以上条件 → UNMATCHED，只返回识别结果本身</li>
 *   <li>标识符冲突（双方都有 ISRC 但不相等）不得强行合并，直接判 UNMATCHED 并记冲突</li>
 *   <li>MusicBrainz 的 score 只代表相关度，绝不参与匹配判定</li>
 * </ul>
 */
@Component
public class MetadataFusionService {

    private static final double S1_CONFIDENCE = 0.95;
    private static final double S2_CONFIDENCE = 0.75;
    /** UNMATCHED 不编造置信度 */
    private static final Double S3_CONFIDENCE = null;
    private static final int DURATION_TOLERANCE_MS = 5000;

    private static final String MUSICBRAINZ = "MUSICBRAINZ";
    private static final String ITUNES = "ITUNES";
    private static final String CANDIDATE = "RECOGNITION_CANDIDATE";
    private static final String REASON_PRIORITY = "SOURCE_PRIORITY";
    private static final String REASON_IDENTIFIER = "IDENTIFIER_MISMATCH";

    /** 时长以识别结果为准（时长是"这段音频多长"，识别结果最贴近）；标识符只认 MusicBrainz */
    private static final List<String> DURATION_RANK = List.of(CANDIDATE, MUSICBRAINZ, ITUNES);
    private static final List<String> IDENTIFIER_RANK = List.of(MUSICBRAINZ);
    /** 商店页只有 Apple 提供；来源不参与融合（被判定为另一首歌）时该字段必须为 null */
    private static final List<String> STORE_PAGE_RANK = List.of(ITUNES);

    public FusionResult fuse(CandidateMetadata candidate, MetadataRecord musicbrainz, MetadataRecord itunes) {
        Source brainz = Source.fromMetadata(MUSICBRAINZ, musicbrainz);
        Source apple = Source.fromMetadata(ITUNES, itunes);
        Source base = Source.fromCandidate(candidate);

        String candidateIsrc = candidate.isrc() == null ? null : candidate.isrc().trim();
        String brainzIsrc = brainz.isrc;

        if (notBlank(candidateIsrc) && notBlank(brainzIsrc) && !candidateIsrc.equalsIgnoreCase(brainzIsrc)) {
            return identifierConflict(base, brainz, candidateIsrc, brainzIsrc);
        }

        boolean isrcMatch = notBlank(candidateIsrc) && notBlank(brainzIsrc)
                && candidateIsrc.equalsIgnoreCase(brainzIsrc);
        boolean mbidMatch = notBlank(candidate.externalId("MBID")) && notBlank(brainz.recordingMbid)
                && candidate.externalId("MBID").equalsIgnoreCase(brainz.recordingMbid);
        boolean appleTrusted = validates(candidate, apple) && !conflictsOnIsrc(candidateIsrc, apple);

        if (isrcMatch || mbidMatch) {
            List<Source> order = new ArrayList<>();
            order.add(brainz);
            order.add(base);
            if (appleTrusted) {
                order.add(apple);
            }
            return assemble(MatchStatus.MATCHED, S1_CONFIDENCE, order, new ArrayList<>(),
                    covers(appleTrusted ? apple : null, brainz));
        }

        if (validates(candidate, brainz)) {
            List<Source> order = new ArrayList<>();
            order.add(brainz);
            order.add(base);
            if (appleTrusted) {
                order.add(apple);
            }
            return assemble(MatchStatus.PARTIAL, S2_CONFIDENCE, order, new ArrayList<>(),
                    covers(appleTrusted ? apple : null, brainz));
        }

        if (appleTrusted) {
            List<Source> order = new ArrayList<>();
            order.add(apple);
            order.add(base);
            return assemble(MatchStatus.PARTIAL, S2_CONFIDENCE, order, new ArrayList<>(),
                    covers(apple, null));
        }

        // S3：外部数据一律不采信，只返回识别结果本身（含识别结果自带的封面为空）
        return assemble(MatchStatus.UNMATCHED, S3_CONFIDENCE, List.of(base), new ArrayList<>(), List.of());
    }

    private FusionResult identifierConflict(Source candidate, Source brainz, String candidateIsrc, String brainzIsrc) {
        Map<String, String> provenance = new LinkedHashMap<>();
        List<FusionConflict> conflicts = new ArrayList<>();
        FusedMetadata metadata = pickFields(List.of(candidate), provenance, conflicts);
        conflicts.add(new FusionConflict("isrc", candidateIsrc, brainzIsrc, MUSICBRAINZ, REASON_IDENTIFIER));
        return new FusionResult(MatchStatus.UNMATCHED, S3_CONFIDENCE, metadata, provenance, conflicts, List.of());
    }

    private FusionResult assemble(MatchStatus status, Double confidence, List<Source> order,
                                  List<FusionConflict> conflicts, List<FusedCover> covers) {
        Map<String, String> provenance = new LinkedHashMap<>();
        FusedMetadata metadata = pickFields(order, provenance, conflicts);
        return new FusionResult(status, confidence, metadata, provenance, conflicts, covers);
    }

    /**
     * 字段级仲裁：按每个字段自己的优先顺序取第一个有效值；后续来源若有不同的非空值则记一条冲突。
     * <p>空值永远不覆盖有效值：null / 空串 / 空列表直接跳过。</p>
     * <p>字段顺序按契约固定：标题/艺人/专辑/发行日 MB → iTunes → 候选；时长 候选 → MB → iTunes；
     * ISRC/MBID 只认 MusicBrainz（AudD 没有 MBID，iTunes 也不提供 ISRC）。</p>
     */
    private FusedMetadata pickFields(List<Source> order, Map<String, String> provenance,
                                     List<FusionConflict> conflicts) {
        String title = pick("title", order, source -> source.title, provenance, conflicts);
        List<String> artists = pick("artists", order, source -> source.artists, provenance, conflicts);
        String album = pick("album", order, source -> source.album, provenance, conflicts);
        LocalDate releaseDate = pick("releaseDate", order, source -> source.releaseDate, provenance, conflicts);
        Integer durationMs = pick("durationMs", ranked(order, DURATION_RANK), source -> source.durationMs,
                provenance, conflicts);
        String isrc = pick("isrc", ranked(order, IDENTIFIER_RANK), source -> source.isrc, provenance, conflicts);
        String recordingMbid = pick("recordingMbid", ranked(order, IDENTIFIER_RANK),
                source -> source.recordingMbid, provenance, conflicts);
        String releaseMbid = pick("releaseMbid", ranked(order, IDENTIFIER_RANK),
                source -> source.releaseMbid, provenance, conflicts);
        String storePageUrl = pick("storePageUrl", ranked(order, STORE_PAGE_RANK),
                source -> source.storePageUrl, provenance, conflicts);
        return new FusedMetadata(title, artists == null ? List.of() : artists, album, releaseDate,
                durationMs, isrc, recordingMbid, releaseMbid, storePageUrl);
    }

    /** 按固定排名重排来源，未出现的来源自动忽略 */
    private List<Source> ranked(List<Source> order, List<String> rank) {
        List<Source> ranked = new ArrayList<>();
        for (String name : rank) {
            for (Source source : order) {
                if (source.name.equals(name)) {
                    ranked.add(source);
                }
            }
        }
        return ranked;
    }

    private <T> T pick(String field, List<Source> order, Function<Source, T> getter,
                       Map<String, String> provenance, List<FusionConflict> conflicts) {
        T chosen = null;
        String chosenSource = null;
        for (Source source : order) {
            T value = getter.apply(source);
            if (isEmpty(value)) {
                continue;
            }
            if (chosen == null) {
                chosen = value;
                chosenSource = source.name;
            } else if (!equivalent(chosen, value)) {
                conflicts.add(new FusionConflict(field, chosen, value, source.name, REASON_PRIORITY));
            }
        }
        if (chosen != null) {
            provenance.put(field, chosenSource);
        }
        return chosen;
    }

    private boolean isEmpty(Object value) {
        if (value == null) {
            return true;
        }
        if (value instanceof String text) {
            return text.isBlank();
        }
        if (value instanceof List<?> list) {
            return list.isEmpty();
        }
        return false;
    }

    /** 只判断"展示上是否是同一个值"，不引入相似度阈值 */
    private boolean equivalent(Object left, Object right) {
        if (left instanceof List<?> leftList && right instanceof List<?> rightList) {
            return normalizeJoin(leftList).equals(normalizeJoin(rightList));
        }
        return normalizeJoin(List.of(String.valueOf(left))).equals(normalizeJoin(List.of(String.valueOf(right))));
    }

    private String normalizeJoin(List<?> values) {
        List<String> normalized = new ArrayList<>();
        for (Object value : values) {
            normalized.add(MetadataText.normalizeName(String.valueOf(value)));
        }
        return String.join(",", normalized);
    }

    /**
     * S2 判定：标题归一相等 + 艺人交集 + 时长差 ≤ 5 秒，三者缺一不成立。
     * <p>艺人必须参与：实测《晴天》在 MusicBrainz 首次搜索返回陈松伶（score=100），
     * 只靠标题或 score 会把别人的歌当成这首。</p>
     */
    private boolean validates(CandidateMetadata candidate, Source source) {
        if (source == null || !source.present()) {
            return false;
        }
        if (!MetadataText.sameTitle(candidate.title(), source.title)) {
            return false;
        }
        if (!MetadataText.artistOverlap(candidate.artists(), source.artists)) {
            return false;
        }
        return candidate.durationMs() != null && source.durationMs != null
                && Math.abs(candidate.durationMs() - source.durationMs()) <= DURATION_TOLERANCE_MS;
    }

    private boolean conflictsOnIsrc(String candidateIsrc, Source source) {
        return notBlank(candidateIsrc) && notBlank(source.isrc)
                && !candidateIsrc.equalsIgnoreCase(source.isrc);
    }

    private List<FusedCover> covers(Source apple, Source brainz) {
        List<FusedCover> covers = new ArrayList<>();
        if (apple != null) {
            for (String url : apple.coverUrls) {
                covers.add(new FusedCover(ITUNES, url, 600));
            }
        }
        if (brainz != null) {
            for (String url : brainz.coverUrls) {
                covers.add(new FusedCover(MUSICBRAINZ, url, 500));
            }
        }
        return covers;
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * 融合内部使用的统一来源视图：把四层 DTO 与识别候选压成同一种形状，
     * 这样字段仲裁只需要"按顺序取值"，不需要分支判断来源类型。
     */
    private record Source(String name, String title, List<String> artists, String album,
                          LocalDate releaseDate, Integer durationMs, String isrc,
                          String recordingMbid, String releaseMbid, List<String> coverUrls,
                          String storePageUrl) {

        static Source fromMetadata(String name, MetadataRecord record) {
            if (record == null || record.recording() == null) {
                return new Source(name, null, List.of(), null, null, null, null, null, null, List.of(), null);
            }
            RecordingDTO recording = record.recording();
            List<ReleaseDTO> releases = record.releases();
            ReleaseDTO primary = releases.isEmpty() ? null : releases.get(0);
            String isrc = recording.externalIds() == null ? null : recording.externalIds().get("ISRC");
            return new Source(name,
                    recording.title(),
                    recording.artists(),
                    primary == null ? null : primary.title(),
                    recording.firstReleaseDate() == null && primary != null
                            ? primary.releaseDate() : recording.firstReleaseDate(),
                    recording.duration() == null ? null : (int) recording.duration().toMillis(),
                    isrc,
                    recording.mbid(),
                    primary == null ? null : primary.mbid(),
                    record.coverUrls(),
                    record.storePageUrl());
        }

        static Source fromCandidate(CandidateMetadata candidate) {
            return new Source(CANDIDATE,
                    candidate.title(),
                    candidate.artists(),
                    candidate.album(),
                    candidate.releaseDate(),
                    candidate.durationMs(),
                    candidate.isrc(),
                    candidate.externalId("MBID"),
                    null,
                    List.of(),
                    null);
        }

        boolean present() {
            return notBlank(title) || !artists.isEmpty();
        }
    }
}
