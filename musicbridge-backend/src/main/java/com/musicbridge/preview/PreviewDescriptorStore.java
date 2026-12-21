package com.musicbridge.preview;

import com.musicbridge.provider.preview.PreviewDescriptor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 试听引用的进程内存储：15 分钟 TTL、不落库、不写文件。
 * <p>过期条目在读写时顺手清理，并设上限防止被大量候选撑爆内存。
 * 进程重启即全部失效，这是刻意的：直链本身会过期，重启后重新查一次更可靠。</p>
 */
@Component
public class PreviewDescriptorStore {

    private static final int MAX_ENTRIES = 2_000;

    private final Map<String, StoredPreview> entries = new ConcurrentHashMap<>();
    private final PreviewProperties properties;
    private final Clock clock;

    public PreviewDescriptorStore(PreviewProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    /** 写入并返回过期时间；同一候选重复写入会顺延有效期 */
    public Instant put(String candidateId, PreviewDescriptor descriptor) {
        purgeExpired();
        if (entries.size() >= MAX_ENTRIES) {
            entries.clear();
        }
        Instant expiresAt = clock.instant().plus(properties.getTtl());
        entries.put(candidateId, new StoredPreview(descriptor, expiresAt));
        return expiresAt;
    }

    public Optional<StoredPreview> find(String candidateId) {
        StoredPreview stored = entries.get(candidateId);
        if (stored == null) {
            return Optional.empty();
        }
        if (!stored.expiresAt().isAfter(clock.instant())) {
            entries.remove(candidateId, stored);
            return Optional.empty();
        }
        return Optional.of(stored);
    }

    public int size() {
        purgeExpired();
        return entries.size();
    }

    private void purgeExpired() {
        Instant now = clock.instant();
        entries.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
    }
}
