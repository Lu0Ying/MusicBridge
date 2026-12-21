package com.musicbridge.provider.musicbrainz;

import java.time.LocalDate;

/**
 * MusicBrainz 发行（release）的精简视图。
 * <p>{@code coverArt} 来自 {@code cover-art-archive.artwork}：null 表示上游没有给出该标记
 * （此时不尝试 CAA，避免把"未知"当成"有封面"）；true/false 才是明确结论。</p>
 */
public record MusicBrainzReleaseRef(String mbid,
                                    String title,
                                    LocalDate date,
                                    String country,
                                    String status,
                                    String mediumFormat,
                                    Boolean coverArt) {

    public boolean hasCoverArt() {
        return Boolean.TRUE.equals(coverArt);
    }
}
