package com.musicbridge.download;

/**
 * 远程文件获取客户端（只读流式转发，不落盘）。
 */
public interface RemoteDownloadClient {

    RemoteDownloadStream open(String sourceUrl, String expectedFormat, long maxBytes);

    static RemoteDownloadClient unavailable(String message) {
        return (sourceUrl, expectedFormat, maxBytes) -> {
            throw new DownloadStreamException("DOWNLOAD_UNAVAILABLE", message, false);
        };
    }
}
