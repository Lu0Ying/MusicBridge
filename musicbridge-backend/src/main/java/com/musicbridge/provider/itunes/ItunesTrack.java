package com.musicbridge.provider.itunes;

import java.time.LocalDate;

/**
 * iTunes Search API 单条曲目结果（只保留本产品用到的字段）。
 */
public record ItunesTrack(String trackId,
                          String trackName,
                          String artistName,
                          String collectionName,
                          LocalDate releaseDate,
                          Long durationMs,
                          String artworkUrl100,
                          String previewUrl,
                          String country,
                          String trackViewUrl) {
}
