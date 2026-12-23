package com.musicbridge.provider.download;

import java.util.List;

/**
 * Provider 返回的完整文件来源描述符。
 * <p>描述符只在后端使用：{@code sourceUrl} 是第三方直链，绝不下发 Renderer；
 * 只有明确确认条目许可与文件公开可下载时 {@code downloadAllowed=true}。</p>
 */
public record DownloadSourceDescriptor(
        String providerId,
        String providerName,
        String sourceKey,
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
        String pageUrl,
        String sourceUrl,
        boolean downloadAllowed,
        String unavailableReason) {

    public DownloadSourceDescriptor {
        artists = artists == null ? List.of() : List.copyOf(artists);
    }

    public boolean usable() {
        return downloadAllowed
                && sourceUrl != null && !sourceUrl.isBlank()
                && sourceKey != null && !sourceKey.isBlank()
                && fileName != null && !fileName.isBlank()
                && format != null && !format.isBlank()
                && licenseUrl != null && !licenseUrl.isBlank();
    }

    public static DownloadSourceDescriptor denied(String providerId, String providerName, String reason) {
        return new DownloadSourceDescriptor(providerId, providerName, null, null, List.of(), null,
                null, null, null, null, null, null, null, null, null, false, reason);
    }
}
