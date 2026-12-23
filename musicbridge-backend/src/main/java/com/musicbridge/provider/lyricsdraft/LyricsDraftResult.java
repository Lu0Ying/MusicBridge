package com.musicbridge.provider.lyricsdraft;

import java.time.Instant;

/**
 * 原创歌词草稿生成结果：只有文本，不包含时间戳，也不代表任何现有歌曲原版歌词。
 */
public record LyricsDraftResult(String content,
                                String providerId,
                                String model,
                                Instant generatedAt) {
}
