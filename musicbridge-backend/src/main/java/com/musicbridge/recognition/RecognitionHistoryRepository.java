package com.musicbridge.recognition;

import java.util.List;

/**
 * 识别历史仓储；所有查询均按认证用户隔离。
 */
public interface RecognitionHistoryRepository {

    /** 幂等写入：同一 recognitionId 只保留一行 */
    void upsert(RecognitionHistoryRecord record);

    /** 确认候选后回填正式 Recording 关联，返回更新行数 */
    int linkRecording(String userId, String recognitionId, String recordingId);

    List<RecognitionHistoryRecord> findPage(String userId, String status, int offset, int limit);

    long count(String userId, String status);
}
