package com.musicbridge.provider.lrclib;

import com.musicbridge.common.RequestContext;
import com.musicbridge.provider.lyrics.LyricsDTO;
import com.musicbridge.provider.lyrics.LyricsKind;
import com.musicbridge.provider.lyrics.LyricsQuery;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LRCLIB 适配器：普通/时间轴歌词、匹配校验与最佳候选选择。
 */
class LrclibLyricsProviderTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-23T12:00:00Z"), ZoneOffset.UTC);
    private static final RequestContext CTX = RequestContext.withBudget("user-1", 3, 2);

    @Test
    void returnsPlainLyricsForMatchedSong() {
        LrclibLyricsProvider provider = new LrclibLyricsProvider(new StubClient(List.of(
                new LrclibLyrics("100", "晴天", "周杰伦", "叶惠美", 269, "第一行\n第二行", null, false))), CLOCK);

        LyricsDTO result = provider.fetch(query("晴天", "周杰伦", "叶惠美", 269_000), CTX);

        assertTrue(result.hasMatch());
        assertEquals(LyricsKind.ORIGINAL, result.kind());
        assertEquals("第一行\n第二行", result.plainText());
        assertTrue(result.lines().isEmpty());
        assertEquals("lrclib", result.source().provider());
        assertEquals("100", result.source().recordId());
        assertEquals("zh-CN", result.language());
    }

    @Test
    void parsesSyncedLyricsIntoStructuredLines() {
        LrclibLyricsProvider provider = new LrclibLyricsProvider(new StubClient(List.of(
                new LrclibLyrics("101", "晴天", "周杰伦", "叶惠美", 269, null,
                        "[00:03.00]从出生那年就飘着\n[00:00.00]故事的小黄花", false))), CLOCK);

        LyricsDTO result = provider.fetch(query("晴天", "周杰伦", "叶惠美", 269_000), CTX);

        assertTrue(result.hasMatch());
        assertEquals(2, result.lines().size());
        assertEquals(0, result.lines().get(0).startMs());
        assertEquals("故事的小黄花", result.lines().get(0).text());
        assertEquals(3000, result.lines().get(1).startMs());
        assertNull(result.plainText());
    }

    @Test
    void rejectsWrongArtistTitleOrDuration() {
        LrclibLyrics wrongArtist = new LrclibLyrics("1", "晴天", "其他歌手", "叶惠美", 269, "词", null, false);
        LrclibLyrics wrongTitle = new LrclibLyrics("2", "晴天娃娃", "周杰伦", "叶惠美", 269, "词", null, false);
        LrclibLyrics wrongDuration = new LrclibLyrics("3", "晴天", "周杰伦", "叶惠美", 400, "词", null, false);
        LrclibLyricsProvider provider = new LrclibLyricsProvider(
                new StubClient(List.of(wrongArtist, wrongTitle, wrongDuration)), CLOCK);

        LyricsDTO result = provider.fetch(query("晴天", "周杰伦", "叶惠美", 269_000), CTX);

        assertFalse(result.hasMatch());
    }

    @Test
    void picksBestScoredCandidateByAlbumAndDuration() {
        LrclibLyrics alternates = new LrclibLyrics("1", "晴天", "周杰伦", "其他专辑", 260, "错误候选", null, false);
        LrclibLyrics exact = new LrclibLyrics("2", "晴天", "周杰伦", "叶惠美", 269, "正确候选", null, false);
        LrclibLyricsProvider provider = new LrclibLyricsProvider(new StubClient(List.of(alternates, exact)), CLOCK);

        LyricsDTO result = provider.fetch(query("晴天", "周杰伦", "叶惠美", 269_000), CTX);

        assertTrue(result.hasMatch());
        assertEquals("正确候选", result.plainText());
        assertEquals("2", result.source().recordId());
    }

    @Test
    void skipsInstrumentalAndInvalidSyncedOnlyResults() {
        LrclibLyrics instrumental = new LrclibLyrics("1", "晴天", "周杰伦", "叶惠美", 269,
                "纯音乐", "[00:00.00]x", true);
        LrclibLyrics brokenSynced = new LrclibLyrics("2", "晴天", "周杰伦", "叶惠美", 269,
                null, "[bad]not a timestamp", false);
        LrclibLyricsProvider provider = new LrclibLyricsProvider(
                new StubClient(List.of(instrumental, brokenSynced)), CLOCK);

        LyricsDTO result = provider.fetch(query("晴天", "周杰伦", "叶惠美", 269_000), CTX);

        assertFalse(result.hasMatch());
    }

    @Test
    void artistOverlapToleratesCombinedArtistNames() {
        LrclibLyrics candidate = new LrclibLyrics("1", "晴天", "周杰伦", "叶惠美", 269, "词", null, false);
        LrclibLyricsProvider provider = new LrclibLyricsProvider(new StubClient(List.of(candidate)), CLOCK);

        LyricsDTO result = provider.fetch(query("晴天", "周杰伦 / 费玉清", "叶惠美", 269_000), CTX);

        assertTrue(result.hasMatch());
    }

    @Test
    void emptySearchOrMissingTitleIsNoMatch() {
        LrclibLyricsProvider provider = new LrclibLyricsProvider(new StubClient(List.of()), CLOCK);
        assertFalse(provider.fetch(query("不存在", "某人", null, null), CTX).hasMatch());
        assertFalse(provider.fetch(new LyricsQuery(null, " ", "某人", null, null, "zh-CN", true), CTX).hasMatch());
    }

    @Test
    void retriesWithoutAlbumWhenAlbumFilterExcludesMatch() {
        LrclibLyrics valid = new LrclibLyrics("200", "晴天", "周杰伦", "叶惠美", 269, "正确歌词", null, false);
        RecordingStubClient client = new RecordingStubClient(albumName -> albumName == null ? List.of(valid) : List.of());

        LyricsDTO result = providerWith(client).fetch(query("晴天", "周杰伦", "错误专辑标签", 269_000), CTX);

        assertTrue(result.hasMatch());
        assertEquals("正确歌词", result.plainText());
        assertEquals("200", result.source().recordId());
        assertEquals(2, client.calls.size());
        assertEquals("错误专辑标签", client.calls.get(0));
        assertNull(client.calls.get(1));
    }

    @Test
    void albumRetryDoesNotRelaxTitleArtistOrDurationValidation() {
        LrclibLyrics wrongDuration = new LrclibLyrics("201", "晴天", "周杰伦", "叶惠美", 400, "错误版本", null, false);
        RecordingStubClient client = new RecordingStubClient(albumName -> albumName == null ? List.of(wrongDuration) : List.of());

        LyricsDTO result = providerWith(client).fetch(query("晴天", "周杰伦", "错误专辑标签", 269_000), CTX);

        assertFalse(result.hasMatch());
        assertEquals(2, client.calls.size());
    }

    private static LrclibLyricsProvider providerWith(LrclibApiClient client) {
        return new LrclibLyricsProvider(client, CLOCK);
    }

    private static LyricsQuery query(String title, String artist, String album, Integer durationMs) {
        return new LyricsQuery(null, title, artist, album,
                durationMs == null ? null : Duration.ofMillis(durationMs), "zh-CN", true);
    }

    private static final class StubClient implements LrclibApiClient {
        private final List<LrclibLyrics> items;

        private StubClient(List<LrclibLyrics> items) {
            this.items = items;
        }

        @Override
        public List<LrclibLyrics> search(String trackName, String artistName, String albumName) {
            return items;
        }
    }

    private static final class RecordingStubClient implements LrclibApiClient {
        private final Function<String, List<LrclibLyrics>> byAlbum;
        private final List<String> calls = new ArrayList<>();

        private RecordingStubClient(Function<String, List<LrclibLyrics>> byAlbum) {
            this.byAlbum = byAlbum;
        }

        @Override
        public List<LrclibLyrics> search(String trackName, String artistName, String albumName) {
            calls.add(albumName);
            return byAlbum.apply(albumName);
        }
    }
}
