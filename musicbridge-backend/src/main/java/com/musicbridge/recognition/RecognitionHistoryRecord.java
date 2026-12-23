package com.musicbridge.recognition;

import java.time.Instant;
import java.util.List;

/**
 * 识别历史快照：独立于 24h 清理的 recognition_task，保存终态状态与歌曲信息。
 * <p>recordingId 在用户确认候选后回填；可空表示尚未关联正式歌曲。</p>
 */
public record RecognitionHistoryRecord(
        String id,
        String userId,
        String recognitionId,
        String status,
        String recordingId,
        String title,
        List<String> artists,
        String album,
        String providerId,
        String errorCode,
        Instant recognizedAt) {

    public RecognitionHistoryRecord {
        artists = artists == null ? List.of() : List.copyOf(artists);
    }
}
