package com.musicbridge.download;

import java.time.Instant;

/**
 * 下载任务记录：只保存来源文件元数据与状态，不保存第三方直链或本地路径。
 */
public record DownloadTaskRecord(
        String id,
        String userId,
        String recordingId,
        String providerId,
        String sourceId,
        String sourceKey,
        String fileName,
        String format,
        String mimeType,
        Long expectedSizeBytes,
        long bytesDownloaded,
        Long totalBytes,
        String license,
        String licenseUrl,
        String pageUrl,
        DownloadTaskStatus status,
        String errorCode,
        String errorMessage,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt) {
}
