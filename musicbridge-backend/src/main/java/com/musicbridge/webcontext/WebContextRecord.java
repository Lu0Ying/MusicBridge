package com.musicbridge.webcontext;

import java.time.Instant;

/**
 * 浏览器网页上下文记录：与 Recording 是不同概念，只通过可空 recording_id 建立关联。
 * 页面标题/视频标题不作为歌曲元数据写入 recording/work。
 */
public record WebContextRecord(
        String id,
        String userId,
        String clientContextId,
        String pageTitle,
        String pageUrl,
        String pageOrigin,
        String videoTitle,
        Integer playbackPositionMs,
        Instant capturedAt,
        String recordingId,
        Instant createdAt,
        Instant updatedAt) {
}
