package com.musicbridge.preview;

/**
 * 试听媒体类型判定：只放行音频（iTunes 的 m4a 预览可能是 {@code audio/x-m4a}）。
 * <p>不按扩展名判断，避免把任意内容当成音频转发。</p>
 */
final class PreviewMedia {

    private PreviewMedia() {
    }

    static boolean isPlayable(String contentType) {
        if (contentType == null) {
            return false;
        }
        String normalized = contentType.toLowerCase(java.util.Locale.ROOT);
        return normalized.startsWith("audio/") || normalized.startsWith("video/mp4");
    }
}
