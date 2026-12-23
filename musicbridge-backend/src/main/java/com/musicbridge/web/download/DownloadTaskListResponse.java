package com.musicbridge.web.download;

import java.util.List;

/**
 * 下载任务分页响应。
 */
public record DownloadTaskListResponse(
        List<DownloadTaskResponse> items,
        int page,
        int size,
        long totalElements,
        int totalPages) {
}
