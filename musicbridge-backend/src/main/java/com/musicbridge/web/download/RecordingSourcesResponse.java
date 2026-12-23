package com.musicbridge.web.download;

import com.musicbridge.error.UserError;

import java.util.List;

/**
 * 歌曲可用来源响应：明确区分 DOWNLOAD / PREVIEW / STORE_PAGE / LOCAL_FILE。
 */
public record RecordingSourcesResponse(
        String recordingId,
        boolean downloadAvailable,
        String downloadUnavailableReason,
        String downloadUnavailableDetail,
        Integer retryAfterSeconds,
        List<DownloadSourceResponse> downloadSources,
        List<SourceCapabilityResponse> capabilities,
        UserError error) {

    public record DownloadSourceResponse(
            String sourceId,
            String providerId,
            String providerName,
            String capability,
            String title,
            List<String> artists,
            String album,
            String fileName,
            String format,
            String mimeType,
            Long sizeBytes,
            String quality,
            String license,
            String licenseUrl,
            String pageUrl) {
    }

    public record SourceCapabilityResponse(
            String capability,
            boolean available,
            String reason,
            String detail,
            String url,
            UserError error) {
    }
}
