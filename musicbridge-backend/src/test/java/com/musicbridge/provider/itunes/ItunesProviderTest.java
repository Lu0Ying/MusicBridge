package com.musicbridge.provider.itunes;

import com.musicbridge.common.RequestContext;
import com.musicbridge.provider.dto.MetadataRecord;
import com.musicbridge.provider.metadata.MetadataQuery;
import com.musicbridge.provider.preview.PreviewDescriptor;
import com.musicbridge.provider.preview.PreviewQuery;
import com.musicbridge.provider.preview.PreviewUnavailableReason;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * iTunes 适配器：地区回退、元数据映射、试听描述符与"单地区无结果 ≠ 歌曲不存在"。
 */
class ItunesProviderTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-21T00:00:00Z"), ZoneOffset.UTC);
    private static final RequestContext CTX = RequestContext.withBudget("local-user", 5, 2);

    private static final ItunesTrack TRACK = new ItunesTrack("123", "晴天", "周杰倫", "葉惠美",
            LocalDate.of(2003, 7, 31), 269746L,
            "https://is1.mzstatic.com/image/thumb/abc/100x100bb.jpg",
            "https://audio-ssl.itunes.apple.com/preview/abc.m4a", "TWN",
            "https://music.apple.com/tw/album/123");

    @Test
    void fallsBackToNextRegionAndReportsHitRegion() {
        Map<String, List<ItunesTrack>> byRegion = new LinkedHashMap<>();
        byRegion.put("TW", List.of());
        byRegion.put("HK", List.of(TRACK));
        byRegion.put("US", List.of());
        ItunesProvider provider = new ItunesProvider(new StubClient(byRegion), CLOCK);

        MetadataRecord record = provider.lookup(MetadataQuery.byTitle("晴天", List.of("周杰倫"), null), CTX);
        PreviewDescriptor preview = provider.describe(
                new PreviewQuery("晴天", List.of("周杰倫"), null, 269746, null), CTX);

        assertTrue(record.hasMatch());
        assertEquals("123", record.recording().externalIds().get("ITUNES_ID"));
        assertEquals("葉惠美", record.releases().get(0).title());
        assertEquals("https://is1.mzstatic.com/image/thumb/abc/600x600bb.jpg", record.coverUrls().get(0));
        assertTrue(preview.available());
        assertEquals("HK", preview.region());
        assertEquals(30, preview.durationSeconds());
        assertEquals("audio/mp4", preview.mimeType());
        // Apple Promo Content 要求展示对应商店页：trackViewUrl 必须原样带出
        assertEquals("https://music.apple.com/tw/album/123", record.storePageUrl());
    }

    @Test
    void storePageMustBeHttpsOtherwiseDropped() {
        List<String> rejected = List.of("http://music.apple.com/tw/album/123", "javascript:alert(1)", "   ");
        for (String trackViewUrl : rejected) {
            ItunesTrack track = new ItunesTrack("123", "晴天", "周杰倫", "葉惠美",
                    LocalDate.of(2003, 7, 31), 269746L,
                    "https://is1.mzstatic.com/image/thumb/abc/100x100bb.jpg",
                    "https://audio-ssl.itunes.apple.com/preview/abc.m4a", "TWN", trackViewUrl);
            ItunesProvider provider = new ItunesProvider(new StubClient(Map.of("TW", List.of(track))), CLOCK);

            MetadataRecord record = provider.lookup(MetadataQuery.byTitle("晴天", List.of("周杰倫"), null), CTX);

            assertTrue(record.hasMatch());
            assertNull(record.storePageUrl(), "非 https 的商店页必须置空：" + trackViewUrl);
        }
    }

    @Test
    void singleRegionEmptyIsNotTreatedAsMissingSong() {
        Map<String, List<ItunesTrack>> byRegion = new LinkedHashMap<>();
        byRegion.put("TW", List.of());
        byRegion.put("HK", List.of(TRACK));
        StubClient client = new StubClient(byRegion);
        ItunesProvider provider = new ItunesProvider(client, CLOCK);

        provider.lookup(MetadataQuery.byTitle("晴天", List.of("周杰倫"), null), CTX);

        assertEquals(List.of("TW", "HK"), client.queriedRegions);
    }

    @Test
    void allRegionsEmptyYieldsUnavailableDescriptorWithReason() {
        Map<String, List<ItunesTrack>> byRegion = new LinkedHashMap<>();
        byRegion.put("TW", List.of());
        byRegion.put("HK", List.of());
        byRegion.put("US", List.of());
        ItunesProvider provider = new ItunesProvider(new StubClient(byRegion), CLOCK);

        PreviewDescriptor preview = provider.describe(
                new PreviewQuery("不存在的歌", List.of("某人"), null, null, null), CTX);

        assertFalse(preview.available());
        assertEquals(PreviewUnavailableReason.REGION_NOT_SUPPORTED, preview.reason());
        assertNull(preview.sourceUrl());
    }

    @Test
    void trackWithoutPreviewUrlIsNoPreviewFound() {
        ItunesTrack withoutPreview = new ItunesTrack("123", "晴天", "周杰倫", "葉惠美",
                LocalDate.of(2003, 7, 31), 269746L,
                "https://is1.mzstatic.com/image/thumb/abc/100x100bb.jpg", null, "TWN", null);
        Map<String, List<ItunesTrack>> byRegion = new LinkedHashMap<>();
        byRegion.put("TW", List.of(withoutPreview));
        ItunesProvider provider = new ItunesProvider(new StubClient(byRegion), CLOCK);

        PreviewDescriptor preview = provider.describe(
                new PreviewQuery("晴天", List.of("周杰倫"), null, null, null), CTX);

        assertFalse(preview.available());
        assertEquals(PreviewUnavailableReason.NO_PREVIEW_FOUND, preview.reason());
        assertEquals("TW", preview.region());
    }

    @Test
    void noSearchResultProducesNonMatchingRecord() {
        ItunesProvider provider = new ItunesProvider(new StubClient(Map.of()), CLOCK);
        MetadataRecord record = provider.lookup(MetadataQuery.byTitle("晴天", List.of("周杰倫"), null), CTX);
        assertFalse(record.hasMatch());
    }

    private static final class StubClient implements ItunesApiClient {

        private final Map<String, List<ItunesTrack>> byRegion;
        private final List<String> queriedRegions = new ArrayList<>();

        private StubClient(Map<String, List<ItunesTrack>> byRegion) {
            this.byRegion = byRegion;
        }

        @Override
        public List<ItunesTrack> search(String term, String country, int limit) {
            queriedRegions.add(country);
            return byRegion.getOrDefault(country, List.of());
        }
    }
}
