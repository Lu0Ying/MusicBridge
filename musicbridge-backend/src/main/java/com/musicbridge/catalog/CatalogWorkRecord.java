package com.musicbridge.catalog;

import java.time.Instant;

/**
 * 待写入的 Work 记录。识别确认只创建本地占位 Work（`source_provider=LOCAL`、无外部 record id）。
 */
public record CatalogWorkRecord(
        String id,
        String title,
        boolean localPlaceholder,
        String language,
        String sourceProvider,
        String sourceRecordId,
        Instant retrievedAt) {
}
