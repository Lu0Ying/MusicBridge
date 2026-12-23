package com.musicbridge.lyricsdraft;

import java.util.List;

/**
 * 歌词草稿分页视图。
 */
public record LyricsDraftPage(List<LyricsDraftView> items, int page, int size,
                              long totalElements, int totalPages) {
}
