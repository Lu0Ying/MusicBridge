package com.musicbridge.recognition;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内指纹暂存：任务异步执行时 Provider 需要指纹原文与时长，但契约禁止落库。
 * <p>任务进入终态或进程重启后即丢弃；因此重启后 PENDING 的指纹任务只能置 CANCELLED，
 * 不支持跨重启恢复（见契约已知限制）。</p>
 */
@Component
public class FingerprintVault {

    /** @param audioDuration 提交时校验过的音频时长，用于重放识别请求 */
    public record Payload(String fingerprint, Duration audioDuration) {
    }

    private final Map<String, Payload> payloads = new ConcurrentHashMap<>();

    public void put(String taskId, String fingerprint, Duration audioDuration) {
        payloads.put(taskId, new Payload(fingerprint, audioDuration));
    }

    public Optional<Payload> take(String taskId) {
        return Optional.ofNullable(payloads.get(taskId));
    }

    public void remove(String taskId) {
        payloads.remove(taskId);
    }
}
