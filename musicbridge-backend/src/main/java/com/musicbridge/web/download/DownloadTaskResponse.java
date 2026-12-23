package com.musicbridge.web.download;

import com.musicbridge.download.DownloadTaskRecord;
import com.musicbridge.download.DownloadTaskService;

import com.musicbridge.error.UserError;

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
        String finishedAt,
        UserError error) {

    public static DownloadTaskResponse from(DownloadTaskRecord task, boolean deduplicated) {
        UserError error = taskError(task);
        return new DownloadTaskResponse(
                task.id(), task.recordingId(), task.providerId(), task.sourceId(),
                task.fileName(), task.format(), task.mimeType(), task.expectedSizeBytes(),
                task.bytesDownloaded(), task.totalBytes(), task.license(), task.licenseUrl(), task.pageUrl(),
                task.status().name(), task.errorCode(), task.errorMessage(), deduplicated,
                text(task.createdAt()), text(task.startedAt()), text(task.finishedAt()), error);
    }

    private static UserError taskError(DownloadTaskRecord task) {
        if (task.status() == com.musicbridge.download.DownloadTaskStatus.FAILED) {
            String code = task.errorCode() == null || task.errorCode().isBlank()
                    ? "DOWNLOAD_FAILED" : task.errorCode();
            return UserError.fromCode(code, task.errorMessage(), "download",
                    java.util.Map.of("providerId", task.providerId() == null ? "unknown" : task.providerId()));
        }
        if (task.status() == com.musicbridge.download.DownloadTaskStatus.CANCELLED) {
            return UserError.fromCode("DOWNLOAD_CANCELLED", "下载已取消，可重新发起下载", "download", null);
        }
        return null;
    }

    private static String text(Instant value) {
        return value == null ? null : value.toString();
    }
}
