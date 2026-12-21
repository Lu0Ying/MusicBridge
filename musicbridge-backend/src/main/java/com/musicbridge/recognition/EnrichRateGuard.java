package com.musicbridge.recognition;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 补全失败节流：同一候选在上游刚刚失败后的 30 秒内重复请求直接 429。
 * <p>动机是契约 §3.4：一次性失败时若客户端疯狂重试，会把上游限流放大成本地雪崩。
 * 只记录"失败时间"，不缓存任何数据。</p>
 */
@Component
public class EnrichRateGuard {

    static final Duration WINDOW = Duration.ofSeconds(30);
    private static final int MAX_ENTRIES = 512;

    private final Map<String, Instant> lastFailures = new ConcurrentHashMap<>();
    private final Clock clock;

    public EnrichRateGuard(Clock clock) {
        this.clock = clock;
    }

    public void requireNotThrottled(String candidateId) {
        Instant failedAt = lastFailures.get(candidateId);
        if (failedAt != null && clock.instant().isBefore(failedAt.plus(WINDOW))) {
            throw RecognitionApiException.rateLimited("上游刚刚失败，请 30 秒后重试");
        }
    }

    public void recordFailure(String candidateId) {
        if (lastFailures.size() >= MAX_ENTRIES) {
            Instant threshold = clock.instant().minus(WINDOW);
            lastFailures.entrySet().removeIf(entry -> entry.getValue().isBefore(threshold));
            if (lastFailures.size() >= MAX_ENTRIES) {
                lastFailures.clear();
            }
        }
        lastFailures.put(candidateId, clock.instant());
    }
}
