package com.musicbridge.web.download;

import com.musicbridge.download.DownloadTaskRecord;
import com.musicbridge.download.DownloadTaskService;

import java.time.Instant;

/**
 * 下载任务响应：只包含来源文件元数据与状态，不含第三方直链或本地路径。
 */
public record DownloadTaskResponse(
        String taskId,
        String recordingId,
        String providerId,
        String sourceId,
        String fileName,
        String format,
        String mimeType,
        Long expectedSizeBytes,
        long bytesDownloaded,
        Long totalBytes,
        String license,
        String licenseUrl,
        String pageUrl,
        String status,
        String errorCode,
        String errorMessage,
        boolean deduplicated,
        String createdAt,
        String startedAt,
        String finishedAt) {

    public static DownloadTaskResponse from(DownloadTaskRecord task, boolean deduplicated) {
        return new DownloadTaskResponse(
                task.id(), task.recordingId(), task.providerId(), task.sourceId(),
                task.fileName(), task.format(), task.mimeType(), task.expectedSizeBytes(),
                task.bytesDownloaded(), task.totalBytes(), task.license(), task.licenseUrl(), task.pageUrl(),
                task.status().name(), task.errorCode(), task.errorMessage(), deduplicated,
                text(task.createdAt()), text(task.startedAt()), text(task.finishedAt()));
    }

    private static String text(Instant value) {
        return value == null ? null : value.toString();
    }
}
