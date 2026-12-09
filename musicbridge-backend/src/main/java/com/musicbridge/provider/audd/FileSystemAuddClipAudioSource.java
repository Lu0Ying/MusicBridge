package com.musicbridge.provider.audd;

import com.musicbridge.clips.ClipRecord;
import com.musicbridge.clips.ClipRepository;
import com.musicbridge.clips.ClipStatus;
import com.musicbridge.security.TempFragmentService;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * 从本地临时片段目录读取待识别音频。
 * <p>按 userId 做归属校验，只读取 STORED 状态的片段；路径由 {@link TempFragmentService} 解析，
 * 对外不暴露绝对路径，也不记录日志。</p>
 */
@Component
public class FileSystemAuddClipAudioSource implements AuddClipAudioSource {

    private final ClipRepository clipRepository;
    private final TempFragmentService fragments;

    public FileSystemAuddClipAudioSource(ClipRepository clipRepository, TempFragmentService fragments) {
        this.clipRepository = clipRepository;
        this.fragments = fragments;
    }

    @Override
    public Optional<AuddAudioClip> load(String userId, String clipId) {
        if (userId == null || userId.isBlank() || clipId == null || clipId.isBlank()) {
            return Optional.empty();
        }
        Optional<ClipRecord> found = clipRepository.findByIdAndUserId(clipId, userId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        ClipRecord clip = found.get();
        if (clip.status() != ClipStatus.STORED) {
            return Optional.empty();
        }
        try {
            Path path = fragments.pathFor(clip.userId(), clip.consentId(), clip.storageName());
            return Optional.of(new AuddAudioClip(Files.readAllBytes(path), clip.storageName(),
                    clip.contentType(), clip.durationMs()));
        } catch (IOException | RuntimeException e) {
            // 片段在预检之后被清理或路径非法：按不可读处理，由调用方归一为输入不可用
            return Optional.empty();
        }
    }
}
