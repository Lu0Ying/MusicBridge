package com.musicbridge.metadata.fusion;

import java.time.LocalDate;
import java.util.List;

/**
 * 融合后的元数据。字段允许为 null：null 表示"确实没有可信值"，
 * 不允许用空串或 0 冒充（与 M2 契约"缺失不补造"一致）。
 */
public record FusedMetadata(String title,
                            List<String> artists,
                            String album,
                            LocalDate releaseDate,
                            Integer durationMs,
                            String isrc,
                            String recordingMbid,
                            String releaseMbid,
                            String storePageUrl) {
}
