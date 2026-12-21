package com.musicbridge.preview;

import com.musicbridge.provider.preview.PreviewDescriptor;

import java.time.Instant;

/**
 * 试听引用：进程内的短期记录，不落库、不保存音频。
 * <p>只保存 Provider 自己返回的直链与过期时间；客户端无法写入，避免出现"代理任意 URL"的通道。</p>
 */
public record StoredPreview(PreviewDescriptor descriptor, Instant expiresAt) {
}
