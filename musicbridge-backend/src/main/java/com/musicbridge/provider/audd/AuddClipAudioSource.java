package com.musicbridge.provider.audd;

import java.util.Optional;

/**
 * 读取已落盘片段字节的端口，供 AudD 适配器外发使用。
 * <p>实现必须按 userId 做归属校验；返回空表示片段不存在、已过期或不可读。</p>
 */
public interface AuddClipAudioSource {

    Optional<AuddAudioClip> load(String userId, String clipId);
}
