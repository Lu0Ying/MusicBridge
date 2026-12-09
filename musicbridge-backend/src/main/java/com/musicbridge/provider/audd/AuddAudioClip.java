package com.musicbridge.provider.audd;

/**
 * 待外发的原始音频片段。
 * <p>只包含字节、展示文件名、MIME 与实测时长；不包含用户名、绝对路径或授权原文。</p>
 */
public record AuddAudioClip(byte[] bytes, String fileName, String contentType, long durationMs) {
}
