package com.musicbridge.provider.download;

import java.util.List;

/**
 * 完整文件来源查询条件：标题、艺人必填其一（标题必填），专辑与时长用于辅助匹配。
 */
public record DownloadQuery(String title, List<String> artists, String album, Integer durationMs) {

    public DownloadQuery {
        artists = artists == null ? List.of() : List.copyOf(artists);
    }
}
