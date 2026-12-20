package com.musicbridge.catalog;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 待写入的 Release 记录。
 * <p>{@code localPlaceholder=true} 表示这条发行只由本地识别候选的专辑名推导，未经外部权威核实；
 * 读取方必须据此区分“本地占位发行”与“外部已核实的正式发行”。</p>
 */
public record CatalogReleaseRecord(
        String id,
        String title,
        LocalDate releaseDate,
        String country,
        String status,
        String mediumFormat,
        boolean localPlaceholder,
        String sourceProvider,
        String sourceRecordId,
        Instant retrievedAt) {
}
