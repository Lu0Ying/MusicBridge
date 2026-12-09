package com.musicbridge.catalog;

import java.time.Instant;
import java.util.Optional;

/**
 * 四层实体的写入口：Work 占位、Recording、external_ref、user_library。
 * <p>只在识曲确认链路使用；不提供 Release/ReleaseTrack 写入，读取端点按实际关联返回。</p>
 */
public interface CatalogRepository {

    /** 按外部标识查找已存在的 Recording（仅 RECORDING 维度） */
    Optional<String> findRecordingIdByExternalId(String idType, String idValue);

    void insertWork(CatalogWorkRecord work);

    void insertRecording(CatalogRecordingRecord recording);

    /** 写入外部标识；唯一键冲突视为已存在，不报错 */
    void insertExternalRef(ExternalRefRecord ref);

    /** 写入用户曲库；唯一键冲突视为已存在 */
    void addToUserLibrary(String userId, String recordingId, Instant addedAt, String source);

    boolean isInUserLibrary(String userId, String recordingId);
}
