package com.musicbridge.lyrics;

/**
 * 只读查询已持久化的翻译/音译变体（不触发外部请求）；不存在时为 null。
 */
public record LyricsVariantsResult(LyricsVariantView translation, LyricsVariantView transliteration) {
}
