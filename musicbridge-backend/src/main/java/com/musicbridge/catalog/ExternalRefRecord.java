package com.musicbridge.catalog;

/**
 * 外部标识记录；`idType` 受 `external_ref_id_type_chk` 约束。
 */
public record ExternalRefRecord(
        String id,
        String entityType,
        String entityId,
        String idType,
        String idValue,
        String sourceProvider,
        boolean primary) {
}
