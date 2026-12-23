package com.musicbridge.provider.lyricsdraft;

/**
 * 原创歌词草稿生成请求：只包含用户主动填写的创作要求，不携带任何现有歌曲歌词。
 */
public record LyricsDraftRequest(String theme,
                                 String targetLanguage,
                                 String mood,
                                 String style,
                                 String structure) {
}
