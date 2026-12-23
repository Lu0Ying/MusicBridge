package com.musicbridge.download;

import com.musicbridge.provider.download.DownloadSourceDescriptor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 来源引用存储：列表接口为每个可用文件签发短期 sourceId，客户端创建任务时只能提交 sourceId，
 * 第三方直链只保留在进程内，过期后必须重新查询来源。
 */
@Component
public class DownloadSourceStore {

    private final Map<String, Map<String, Entry>> entries = new ConcurrentHashMap<>();

    public List<IssuedSource> putAll(String userId, String recordingId,
                                     List<DownloadSourceDescriptor> descriptors,
                                     Clock clock, Duration ttl) {
        String key = scopeKey(userId, recordingId);
        Map<String, Entry> issued = new LinkedHashMap<>();
        Instant now = clock.instant();
        Instant expiresAt = now.plus(ttl == null || ttl.isNegative() || ttl.isZero()
                ? Duration.ofMinutes(15) : ttl);
        List<IssuedSource> result = descriptors.stream().map(descriptor -> {
            String sourceId = UUID.randomUUID().toString();
            issued.put(sourceId, new Entry(descriptor, expiresAt));
            return new IssuedSource(sourceId, descriptor);
        }).toList();
        if (issued.isEmpty()) {
            entries.remove(key);
        } else {
            entries.put(key, issued);
        }
        return result;
    }

    public Optional<DownloadSourceDescriptor> find(String userId, String recordingId,
                                                   String sourceId, Clock clock) {
        if (sourceId == null || sourceId.isBlank()) {
            return Optional.empty();
        }
        Map<String, Entry> issued = entries.get(scopeKey(userId, recordingId));
        if (issued == null) {
            return Optional.empty();
        }
        Entry entry = issued.get(sourceId);
        if (entry == null || !clock.instant().isBefore(entry.expiresAt())) {
            if (entry != null) {
                issued.remove(sourceId);
            }
            return Optional.empty();
        }
        return Optional.of(entry.descriptor());
    }

    public void clear(String userId, String recordingId) {
        entries.remove(scopeKey(userId, recordingId));
    }

    private static String scopeKey(String userId, String recordingId) {
        return String.valueOf(userId) + "|" + recordingId;
    }

    public record IssuedSource(String sourceId, DownloadSourceDescriptor descriptor) {
    }

    private record Entry(DownloadSourceDescriptor descriptor, Instant expiresAt) {
    }
}
