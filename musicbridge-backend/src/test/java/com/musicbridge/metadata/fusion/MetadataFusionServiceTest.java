package com.musicbridge.metadata.fusion;

import com.musicbridge.provider.dto.MetadataRecord;
import com.musicbridge.provider.dto.RecordingDTO;
import com.musicbridge.provider.dto.ReleaseDTO;
import com.musicbridge.provider.dto.SourceRef;
import com.musicbridge.provider.dto.VersionType;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 融合与仲裁规则：每条规则都用固定样本证明，不依赖任何网络与真实 Provider。
 * <p>样本中的艺人写法刻意保持一致（同为"周杰倫"），因为当前实现不做繁简转换，
 * 该限制由 {@link #traditionalSimplifiedArtistNamesDoNotMatch()} 单独固定下来。</p>
 */
class MetadataFusionServiceTest {

    private final MetadataFusionService service = new MetadataFusionService();

    private static CandidateMetadata candidate(String isrc) {
        return new CandidateMetadata("晴天", List.of("周杰倫"), "葉惠美", 269746,
                LocalDate.of(2003, 7, 31), isrc == null ? Map.of() : Map.of("ISRC", isrc));
    }

    private static CandidateMetadata candidateWithSimplifiedAlbum(String isrc) {
        return new CandidateMetadata("晴天", List.of("周杰倫"), "叶惠美", 269746,
                LocalDate.of(2003, 7, 31), Map.of("ISRC", isrc));
    }

    private static MetadataRecord brainz(String recordingMbid, String isrc, String album,
                                         LocalDate date, Integer durationMs, List<String> artists,
                                         List<String> coverUrls) {
        RecordingDTO recording = new RecordingDTO(recordingMbid, "晴天", artists,
                isrc == null ? Map.of() : Map.of("ISRC", isrc),
                durationMs == null ? null : Duration.ofMillis(durationMs), date,
                VersionType.ORIGINAL, null);
        List<ReleaseDTO> releases = album == null ? List.of()
                : List.of(new ReleaseDTO("rel-1", album, date, "TW", "Official", "CD"));
        return new MetadataRecord(null, recording, releases, List.of(), coverUrls, null,
                new SourceRef("musicbrainz", recordingMbid, "CC0", Instant.EPOCH));
    }

    private static MetadataRecord itunes(String album, LocalDate date, Integer durationMs,
                                         List<String> artists, List<String> coverUrls) {
        return itunesWithStorePage(album, date, durationMs, artists, coverUrls, null);
    }

    private static MetadataRecord itunesWithStorePage(String album, LocalDate date, Integer durationMs,
                                                      List<String> artists, List<String> coverUrls,
                                                      String storePageUrl) {
        RecordingDTO recording = new RecordingDTO(null, "晴天", artists,
                Map.of("ITUNES_ID", "123"), durationMs == null ? null : Duration.ofMillis(durationMs),
                date, VersionType.ORIGINAL, null);
        List<ReleaseDTO> releases = album == null ? List.of()
                : List.of(new ReleaseDTO(null, album, date, "TW", "official", null));
        return new MetadataRecord(null, recording, releases, List.of(), coverUrls, null,
                new SourceRef("itunes", "123", "APPLE_PROMO_CONTENT", Instant.EPOCH), storePageUrl);
    }

    @Test
    void isrcMatchProducesMatchedWithNinetyFiveConfidence() {
        FusionResult result = service.fuse(candidate("TW-K12-03-00001"),
                brainz("rec-1", "TW-K12-03-00001", "葉惠美", LocalDate.of(2003, 7, 31), 269000,
                        List.of("周杰倫"), List.of()), null);

        assertEquals(MatchStatus.MATCHED, result.matchStatus());
        assertEquals(0.95, result.confidence(), 0.0001);
        assertEquals("rec-1", result.metadata().recordingMbid());
        assertEquals("MUSICBRAINZ", result.provenance().get("recordingMbid"));
        // 两侧时长不同（269746 vs 269000）属于真实分歧，必须被记下来而不是静默取其一
        assertTrue(result.conflicts().stream().anyMatch(conflict -> "durationMs".equals(conflict.field())));
    }

    @Test
    void conflictingIsrcIsNeverMerged() {
        FusionResult result = service.fuse(candidate("TW-K12-03-00001"),
                brainz("rec-1", "TW-K12-03-99999", "葉惠美", LocalDate.of(2003, 7, 31), 269000,
                        List.of("周杰倫"), List.of()), null);

        assertEquals(MatchStatus.UNMATCHED, result.matchStatus());
        assertNull(result.confidence());
        assertNull(result.metadata().recordingMbid());
        assertEquals("RECOGNITION_CANDIDATE", result.provenance().get("title"));
        assertEquals(1, result.conflicts().size());
        assertEquals("isrc", result.conflicts().get(0).field());
        assertEquals("IDENTIFIER_MISMATCH", result.conflicts().get(0).reason());
    }

    @Test
    void sameTitleDifferentArtistIsRejected() {
        FusionResult result = service.fuse(candidate(null),
                brainz("rec-csl", null, "同名专辑", LocalDate.of(1996, 1, 1), 269000,
                        List.of("陈松伶"), List.of()), null);

        assertEquals(MatchStatus.UNMATCHED, result.matchStatus());
        assertEquals(List.of("周杰倫"), result.metadata().artists());
        assertNull(result.metadata().recordingMbid());
    }

    @Test
    void highScoreWithWrongArtistIsStillRejected() {
        // 直接照着实测坑构造：MusicBrainz 首条返回 score=100 的陈松伶
        MetadataRecord wrongArtist = brainz("rec-csl", null, "陈松伶精选",
                LocalDate.of(1996, 1, 1), 269746, List.of("陈松伶"), List.of());
        FusionResult result = service.fuse(candidate(null), wrongArtist, null);

        assertEquals(MatchStatus.UNMATCHED, result.matchStatus());
        assertEquals("晴天", result.metadata().title());
        assertTrue(result.covers().isEmpty());
    }

    @Test
    void traditionalSimplifiedArtistNamesDoNotMatch() {
        // 已知限制：不做繁简转换，写法不同即视为不同艺人（S2 不成立，S1 ISRC 路径不受影响）
        CandidateMetadata simplified = new CandidateMetadata("晴天", List.of("周杰伦"), "葉惠美",
                269746, LocalDate.of(2003, 7, 31), Map.of());
        FusionResult result = service.fuse(simplified,
                brainz("rec-1", null, "葉惠美", LocalDate.of(2003, 7, 31), 269746,
                        List.of("周杰倫"), List.of()), null);

        assertEquals(MatchStatus.UNMATCHED, result.matchStatus());
    }

    @Test
    void artistMustParticipateSoEmptyCandidateArtistsNeverMatch() {
        CandidateMetadata noArtist = new CandidateMetadata("晴天", List.of(), null, 269746, null, Map.of());
        FusionResult result = service.fuse(noArtist,
                brainz("rec-1", null, "葉惠美", LocalDate.of(2003, 7, 31), 269746,
                        List.of("周杰倫"), List.of()), null);

        assertEquals(MatchStatus.UNMATCHED, result.matchStatus());
    }

    @Test
    void titleArtistAndDurationWithinFiveSecondsGivePartial() {
        FusionResult result = service.fuse(candidate(null),
                brainz("rec-1", null, "葉惠美", LocalDate.of(2003, 7, 31), 271000,
                        List.of("周杰倫"), List.of()), null);

        assertEquals(MatchStatus.PARTIAL, result.matchStatus());
        assertEquals(0.75, result.confidence(), 0.0001);
        assertEquals("rec-1", result.metadata().recordingMbid());
    }

    @Test
    void durationBeyondToleranceIsNotAMatch() {
        FusionResult result = service.fuse(candidate(null),
                brainz("rec-1", null, "葉惠美", LocalDate.of(2003, 7, 31), 280000,
                        List.of("周杰倫"), List.of()), null);

        assertEquals(MatchStatus.UNMATCHED, result.matchStatus());
    }

    @Test
    void missingDurationCannotSatisfyTitleArtistMatch() {
        FusionResult result = service.fuse(candidate(null),
                brainz("rec-1", null, "葉惠美", LocalDate.of(2003, 7, 31), null,
                        List.of("周杰倫"), List.of()), null);

        assertEquals(MatchStatus.UNMATCHED, result.matchStatus());
    }

    @Test
    void higherPrioritySourceWinsAndLowerValueIsReportedAsConflict() {
        FusionResult result = service.fuse(candidateWithSimplifiedAlbum("TW-K12-03-00001"),
                brainz("rec-1", "TW-K12-03-00001", "葉惠美", LocalDate.of(2003, 7, 31), 269746,
                        List.of("周杰倫"), List.of()), null);

        assertEquals("葉惠美", result.metadata().album());
        assertEquals("MUSICBRAINZ", result.provenance().get("album"));
        assertTrue(result.conflicts().stream().anyMatch(conflict -> "album".equals(conflict.field())
                && "RECOGNITION_CANDIDATE".equals(conflict.source())));
    }

    @Test
    void emptyValueNeverOverwritesValidValue() {
        FusionResult result = service.fuse(candidate("TW-K12-03-00001"),
                brainz("rec-1", "TW-K12-03-00001", null, null, 269746, List.of("周杰倫"), List.of()),
                null);

        assertEquals(MatchStatus.MATCHED, result.matchStatus());
        assertEquals("葉惠美", result.metadata().album());
        assertEquals("RECOGNITION_CANDIDATE", result.provenance().get("album"));
        assertEquals(LocalDate.of(2003, 7, 31), result.metadata().releaseDate());
    }

    @Test
    void multiProviderFieldsAreMergedWithPerFieldProvenance() {
        FusionResult result = service.fuse(candidate(null),
                brainz("rec-1", null, "葉惠美", LocalDate.of(2003, 7, 31), 269000,
                        List.of("周杰倫"), List.of()),
                itunes("叶惠美", LocalDate.of(2003, 7, 31), 269746, List.of("周杰倫"), List.of()));

        assertEquals(MatchStatus.PARTIAL, result.matchStatus());
        assertEquals("MUSICBRAINZ", result.provenance().get("album"));
        assertEquals("MUSICBRAINZ", result.provenance().get("recordingMbid"));
        assertEquals("RECOGNITION_CANDIDATE", result.provenance().get("durationMs"));
        assertFalse(result.provenance().isEmpty());
    }

    @Test
    void itunesAloneCanSatisfyTitleArtistDurationMatch() {
        FusionResult result = service.fuse(candidate(null), null,
                itunes("叶惠美", LocalDate.of(2003, 7, 31), 269746, List.of("周杰倫"), List.of()));

        assertEquals(MatchStatus.PARTIAL, result.matchStatus());
        assertEquals("叶惠美", result.metadata().album());
        assertEquals("ITUNES", result.provenance().get("album"));
    }

    @Test
    void coversPreferItunesThenCoverArtArchive() {
        FusionResult result = service.fuse(candidate("TW-K12-03-00001"),
                brainz("rec-1", "TW-K12-03-00001", "葉惠美", LocalDate.of(2003, 7, 31), 269746,
                        List.of("周杰倫"), List.of("https://coverartarchive.org/release/rel-1/front-500")),
                itunes("葉惠美", LocalDate.of(2003, 7, 31), 269746, List.of("周杰倫"),
                        List.of("https://is1.mzstatic.com/image/thumb/abc/600x600bb.jpg")));

        assertEquals(2, result.covers().size());
        assertEquals("ITUNES", result.covers().get(0).source());
        assertEquals("MUSICBRAINZ", result.covers().get(1).source());
    }

    @Test
    void unmatchedKeepsBaseRecognitionAndDropsExternalCovers() {        FusionResult result = service.fuse(candidate(null),
                brainz("rec-1", null, "葉惠美", LocalDate.of(2003, 7, 31), 269000,
                        List.of("陈松伶"), List.of("https://coverartarchive.org/release/rel-1/front-500")),
                itunes("别的专辑", null, null, List.of("别人"),
                        List.of("https://is1.mzstatic.com/image/thumb/abc/600x600bb.jpg")));

        assertEquals(MatchStatus.UNMATCHED, result.matchStatus());
        assertEquals("晴天", result.metadata().title());
        assertEquals(List.of("周杰倫"), result.metadata().artists());
        assertTrue(result.covers().isEmpty());
        assertEquals("RECOGNITION_CANDIDATE", result.provenance().get("artists"));
    }

    @Test
    void itunesStorePageIsExposedWithFieldProvenance() {
        // Apple Promo Content 要求展示对应商店页，链接必须原样透出并标来源
        FusionResult result = service.fuse(candidate(null), null,
                itunesWithStorePage("葉惠美", LocalDate.of(2003, 7, 31), 269746, List.of("周杰倫"),
                        List.of(), "https://music.apple.com/tw/album/x/535824731?i=535824738"));

        assertEquals("https://music.apple.com/tw/album/x/535824731?i=535824738",
                result.metadata().storePageUrl());
        assertEquals("ITUNES", result.provenance().get("storePageUrl"));
    }

    @Test
    void storePageStaysNullWhenUpstreamProvidesNoLink() {
        FusionResult result = service.fuse(candidate(null), null,
                itunes("葉惠美", LocalDate.of(2003, 7, 31), 269746, List.of("周杰倫"), List.of()));

        assertNull(result.metadata().storePageUrl());
        assertFalse(result.provenance().containsKey("storePageUrl"));
    }

    @Test
    void storePageIsDroppedWhenItunesIsJudgedAnotherSong() {
        // iTunes 被判为另一首歌（来源不参与融合）时，不能把它的曲目页当成本曲目的商店页
        FusionResult result = service.fuse(candidate("TW-K12-03-00001"),
                brainz("rec-1", "TW-K12-03-00001", "葉惠美", LocalDate.of(2003, 7, 31), 269746,
                        List.of("周杰倫"), List.of()),
                itunesWithStorePage("别的专辑", null, 180000, List.of("别人"),
                        List.of(), "https://music.apple.com/tw/album/other/1?i=2"));

        assertEquals(MatchStatus.MATCHED, result.matchStatus());
        assertNull(result.metadata().storePageUrl());
        assertFalse(result.provenance().containsKey("storePageUrl"));
    }
}
