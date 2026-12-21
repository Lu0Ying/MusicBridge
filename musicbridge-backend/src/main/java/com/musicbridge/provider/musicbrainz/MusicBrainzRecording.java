package com.musicbridge.provider.musicbrainz;

import java.util.List;

/**
 * MusicBrainz 录音（recording）的精简视图。
 * <p>{@code score} 只在搜索接口返回。MusicBrainz 的 score 只表示"这条结果与该查询串的相关度"，
 * 不表示"就是这首歌"，因此不能作为匹配依据（实测：搜《晴天》首条为陈松伶、score=100）。</p>
 */
public record MusicBrainzRecording(String mbid,
                                   String title,
                                   List<String> artists,
                                   List<String> isrcs,
                                   Long lengthMs,
                                   List<MusicBrainzReleaseRef> releases,
                                   Integer score) {

    public MusicBrainzRecording {
        artists = artists == null ? List.of() : List.copyOf(artists);
        isrcs = isrcs == null ? List.of() : List.copyOf(isrcs);
        releases = releases == null ? List.of() : List.copyOf(releases);
    }

    public boolean isValid() {
        return mbid != null && !mbid.isBlank() && title != null && !title.isBlank();
    }
}
