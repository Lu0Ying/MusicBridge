package com.musicbridge.provider.lrclib;

import com.musicbridge.common.RequestContext;
import com.musicbridge.lyrics.LrcParser;
import com.musicbridge.metadata.MetadataText;
import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.dto.SourceRef;
import com.musicbridge.provider.health.ProviderConfigStatus;
import com.musicbridge.provider.health.ProviderHealth;
import com.musicbridge.provider.lyrics.LyricLineDTO;
import com.musicbridge.provider.lyrics.LyricsDTO;
import com.musicbridge.provider.lyrics.LyricsKind;
import com.musicbridge.provider.lyrics.LyricsProvider;
import com.musicbridge.provider.lyrics.LyricsQuery;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * LRCLIB 歌词适配器：调用 /api/search 并按标题、艺人、时长、专辑校验匹配后返回歌词。
 * <p>匹配不通过一律按无匹配处理，绝不把同名但艺人/时长明显不符的歌词当作结果。</p>
 */
@Component
public class LrclibLyricsProvider implements LyricsProvider {

    public static final String PROVIDER_ID = "lrclib";
    private static final int DURATION_TOLERANCE_MS = 5_000;

    private final LrclibApiClient apiClient;
    private final Clock clock;

    public LrclibLyricsProvider(LrclibApiClient apiClient, Clock clock) {
        this.apiClient = apiClient;
        this.clock = clock;
    }

    @Override
    public String id() {
        return PROVIDER_ID;
    }

    @Override
    public ProviderCapability capability() {
        return ProviderCapability.LYRICS;
    }

    @Override
    public LyricsDTO fetch(LyricsQuery query, RequestContext ctx) {
        if (query == null || query.title() == null || query.title().isBlank()) {
            return empty(query);
        }
        LyricsDTO matched = selectBest(query, apiClient.search(query.title(), query.artist(), query.album()));
        if (matched.hasMatch()) {
            return matched;
        }
        // 本地导入曲目的专辑标签常与 LRCLIB 不一致；仅当带专辑检索无匹配时去掉 album_name 再查一次，
        // 仍由 matches() 严格校验标题/艺人/时长，不降低匹配标准
        if (query.album() != null && !query.album().isBlank()) {
            LyricsDTO retry = selectBest(query, apiClient.search(query.title(), query.artist(), null));
            if (retry.hasMatch()) {
                return retry;
            }
        }
        return empty(query);
    }

    private LyricsDTO selectBest(LyricsQuery query, List<LrclibLyrics> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return empty(query);
        }
        List<Scored> scored = new ArrayList<>();
        for (LrclibLyrics candidate : candidates) {
            if (candidate == null || !candidate.hasLyrics()) {
                continue;
            }
            if (!matches(query, candidate)) {
                continue;
            }
            scored.add(new Scored(candidate, score(query, candidate)));
        }
        scored.sort(Comparator.comparingInt(Scored::score).reversed());
        for (Scored item : scored) {
            LrclibLyrics candidate = item.lyrics();
            List<LyricLineDTO> lines = LrcParser.parse(candidate.syncedLyrics());
            String plainText = blankToNull(candidate.plainLyrics());
            if (plainText == null && lines.isEmpty()) {
                continue;
            }
            String language = query.language() == null || query.language().isBlank()
                    ? "und" : query.language().trim();
            SourceRef source = new SourceRef(PROVIDER_ID, candidate.id(), "LRCLIB", clock.instant());
            return new LyricsDTO("lrclib-" + candidate.id(), null, LyricsKind.ORIGINAL, language,
                    plainText, lines, source);
        }
        return empty(query);
    }

    private boolean matches(LyricsQuery query, LrclibLyrics candidate) {
        if (!MetadataText.sameTitle(query.title(), candidate.trackName())) {
            return false;
        }
        if (query.artist() != null && !query.artist().isBlank()) {
            if (candidate.artistName() == null || candidate.artistName().isBlank()) {
                return false;
            }
            if (!artistMatches(query.artist(), candidate.artistName())) {
                return false;
            }
        }
        if (query.duration() != null && candidate.durationSeconds() != null) {
            long candidateMs = candidate.durationSeconds() * 1000L;
            if (Math.abs(query.duration().toMillis() - candidateMs) > DURATION_TOLERANCE_MS) {
                return false;
            }
        }
        return true;
    }

    private static boolean artistMatches(String queryArtist, String candidateArtist) {
        String left = MetadataText.normalizeName(queryArtist);
        String right = MetadataText.normalizeName(candidateArtist);
        return !left.isEmpty() && !right.isEmpty() && (left.contains(right) || right.contains(left));
    }

    private int score(LyricsQuery query, LrclibLyrics candidate) {
        int score = 0;
        String queryAlbum = MetadataText.normalizeName(query.album());
        String candidateAlbum = MetadataText.normalizeName(candidate.albumName());
        if (!queryAlbum.isEmpty() && !candidateAlbum.isEmpty()) {
            if (queryAlbum.equals(candidateAlbum) || queryAlbum.contains(candidateAlbum)
                    || candidateAlbum.contains(queryAlbum)) {
                score += 3;
            }
        }
        if (query.duration() != null && candidate.durationSeconds() != null) {
            long diff = Math.abs(query.duration().toMillis() - candidate.durationSeconds() * 1000L);
            if (diff <= 1_000) {
                score += 2;
            } else if (diff <= DURATION_TOLERANCE_MS) {
                score += 1;
            }
        }
        if (candidate.syncedLyrics() != null && !candidate.syncedLyrics().isBlank()) {
            score += 1;
        }
        return score;
    }

    private LyricsDTO empty(LyricsQuery query) {
        String language = query == null || query.language() == null || query.language().isBlank()
                ? "und" : query.language().trim();
        Instant now = clock.instant();
        return new LyricsDTO(null, null, LyricsKind.ORIGINAL, language, null, List.of(),
                new SourceRef(PROVIDER_ID, null, "LRCLIB", now));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    @Override
    public ProviderConfigStatus checkConfig() {
        return ProviderConfigStatus.ok();
    }

    @Override
    public ProviderHealth probeHealth() {
        return ProviderHealth.ok("LRCLIB 只读接口，不参与主动探测");
    }

    private record Scored(LrclibLyrics lyrics, int score) {
    }
}
