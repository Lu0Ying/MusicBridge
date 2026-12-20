package com.musicbridge.catalog;

import java.time.Instant;
import java.util.Optional;

/**
 * 四层实体的写入口：Work 占位、Recording、Release（含本地占位发行）、ReleaseTrack、external_ref、user_library。
 * <p>只在识曲确认链路使用；读取端点按实际关联返回，不补造四层结构。</p>
 */
public interface CatalogRepository {

    /** 按外部标识查找已存在的 Recording（仅 RECORDING 维度） */
    Optional<String> findRecordingIdByExternalId(String idType, String idValue);

    void insertWork(CatalogWorkRecord work);

    void insertRecording(CatalogRecordingRecord recording);

    /** 写入发行；是否为本地占位由 {@link CatalogReleaseRecord#localPlaceholder()} 显式标记 */
    void insertRelease(CatalogReleaseRecord release);

    /** 建立 Recording 在 Release 中的曲目关联 */
    void insertReleaseTrack(CatalogReleaseTrackRecord track);

    /** 写入外部标识；唯一键冲突视为已存在，不报错 */
    void insertExternalRef(ExternalRefRecord ref);

    /** 写入用户曲库；唯一键冲突视为已存在 */
    void addToUserLibrary(String userId, String recordingId, Instant addedAt, String source);

    boolean isInUserLibrary(String userId, String recordingId);
}
