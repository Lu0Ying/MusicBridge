package com.musicbridge.catalog;

import java.time.Instant;

/**
 * 外部标识记录；`idType` 受 `external_ref_id_type_chk` 约束。
 * <p>V7 起补齐“四项留痕”：{@code sourceProvider}、{@code sourceRecordId}、{@code sourceLicense}、
 * {@code retrievedAt}。来源记录与许可未知时保持 null，不补造。</p>
 */
public record ExternalRefRecord(
        String id,
        String entityType,
        String entityId,
        String idType,
        String idValue,
        String sourceProvider,
        boolean primary,
        String sourceRecordId,
        String sourceLicense,
        Instant retrievedAt) {
}
