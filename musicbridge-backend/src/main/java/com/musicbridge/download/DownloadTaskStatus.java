package com.musicbridge.download;

/**
 * M6 对外下载任务状态机：READY -> RUNNING -> COMPLETED / FAILED / CANCELLED。
 */
public enum DownloadTaskStatus {
    READY,
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED;

    public boolean terminal() {
        return this == COMPLETED || this == FAILED || this == CANCELLED;
    }
}
