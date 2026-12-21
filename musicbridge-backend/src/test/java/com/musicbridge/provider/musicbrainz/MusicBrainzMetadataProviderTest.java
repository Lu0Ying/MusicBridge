package com.musicbridge.provider.musicbrainz;

import com.musicbridge.common.RequestContext;
import com.musicbridge.provider.dto.MetadataRecord;
import com.musicbridge.provider.metadata.MetadataQuery;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MusicBrainz 适配器映射：只做 HTTP 结果 → 四层 DTO 的规范化，不做匹配判定。
 */
class MusicBrainzMetadataProviderTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-21T00:00:00Z"), ZoneOffset.UTC);
    private static final RequestContext CTX = RequestContext.withBudget("local-user", 5, 2);

    @Test
    void mapsIsrcLengthAndEarliestOfficialRelease() {
        MusicBrainzApiClient client = new StubClient(new MusicBrainzRecording(
                "rec-1", "晴天", List.of("周杰倫"), List.of("TW-K12-03-00001"), 269746L,
                List.of(
                        new MusicBrainzReleaseRef("rel-b", "十一月的蕭邦", LocalDate.of(2005, 11, 1),
                                "TW", "Official", "CD", false),
                        new MusicBrainzReleaseRef("rel-a", "葉惠美", LocalDate.of(2003, 7, 31),
                                "TW", "Official", "CD", true)),
                100));
        MusicBrainzMetadataProvider provider = new MusicBrainzMetadataProvider(client, CLOCK);

        MetadataRecord record = provider.lookup(MetadataQuery.byIsrc("TW-K12-03-00001"), CTX);

        assertTrue(record.hasMatch());
        assertEquals("周杰倫", record.recording().artists().get(0));
        assertEquals("TW-K12-03-00001", record.recording().externalIds().get("ISRC"));
        assertEquals(Duration.ofMillis(269746), record.recording().duration());
        assertEquals(LocalDate.of(2003, 7, 31), record.recording().firstReleaseDate());
        assertEquals(2, record.releases().size());
        assertEquals("musicbrainz", record.source().provider());
    }

    @Test
    void registersCoverArtArchiveUrlOnlyWhenArtworkFlagIsTrue() {
        MusicBrainzMetadataProvider provider = new MusicBrainzMetadataProvider(
                new StubClient(recordingWithArtwork(true)), CLOCK);
        assertEquals(List.of(MusicBrainzMetadataProvider.COVER_ART_ARCHIVE_BASE
                        + "/release/rel-a/front-500"),
                provider.lookup(MetadataQuery.byIsrc("ISRC-1"), CTX).coverUrls());
    }

    @Test
    void artworkFalseMeansNoCoverUrl() {
        MusicBrainzMetadataProvider provider = new MusicBrainzMetadataProvider(
                new StubClient(recordingWithArtwork(false)), CLOCK);
        assertTrue(provider.lookup(MetadataQuery.byIsrc("ISRC-1"), CTX).coverUrls().isEmpty());
    }

    @Test
    void unknownArtworkFlagIsNotTreatedAsAvailableCover() {
        MusicBrainzMetadataProvider provider = new MusicBrainzMetadataProvider(
                new StubClient(recordingWithArtwork(null)), CLOCK);
        assertTrue(provider.lookup(MetadataQuery.byIsrc("ISRC-1"), CTX).coverUrls().isEmpty());
    }

    @Test
    void noUpstreamResultProducesNonMatchingRecord() {
        MusicBrainzMetadataProvider provider = new MusicBrainzMetadataProvider(new StubClient(null), CLOCK);
        MetadataRecord record = provider.lookup(MetadataQuery.byTitle("晴天", List.of("周杰倫"), null), CTX);
        assertFalse(record.hasMatch());
        assertNotNull(record.source());
    }

    private MusicBrainzRecording recordingWithArtwork(Boolean artwork) {
        return new MusicBrainzRecording("rec-1", "晴天", List.of("周杰倫"), List.of("ISRC-1"), 269000L,
                List.of(new MusicBrainzReleaseRef("rel-a", "葉惠美", LocalDate.of(2003, 7, 31),
                        "TW", "Official", "CD", artwork)),
                90);
    }

    /** 桩：只返回预置结果，记录调用方式，不发任何网络请求 */
    private record StubClient(MusicBrainzRecording result) implements MusicBrainzApiClient {

        @Override
        public MusicBrainzRecording fetchRecordingByMbid(String mbid) {
            return result;
        }

        @Override
        public MusicBrainzRecording searchRecordingByIsrc(String isrc) {
            return result;
        }

        @Override
        public MusicBrainzRecording searchRecording(String title, List<String> artists) {
            return result;
        }
    }
}
