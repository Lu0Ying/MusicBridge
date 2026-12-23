package com.musicbridge.download;

import java.util.List;

/**
 * 歌曲获取能力查询结果（内部模型，由控制器投影为响应 DTO）。
 */
public record RecordingSourcesResult(
        String recordingId,
        List<PublicDownloadSource> downloadSources,
        boolean downloadAvailable,
        String downloadUnavailableReason,
        String downloadUnavailableDetail,
        Integer retryAfterSeconds,
        List<SourceCapabilityStatus> capabilities) {

    public record PublicDownloadSource(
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

    public record SourceCapabilityStatus(
            String capability,
            boolean available,
            String reason,
            String detail,
            String url,
            com.musicbridge.error.UserError error) {

        public SourceCapabilityStatus(String capability, boolean available, String reason,
                                      String detail, String url) {
            this(capability, available, reason, detail, url,
                    available || reason == null || reason.isBlank() ? null
                            : com.musicbridge.error.UserError.fromCode(reason, detail,
                            "download".equalsIgnoreCase(capability) || "DOWNLOAD".equalsIgnoreCase(capability)
                                    ? "download" : "preview", null));
        }
    }
}
