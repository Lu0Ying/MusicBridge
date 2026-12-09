package com.musicbridge.provider.observability;

import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.error.ProviderErrorCode;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

/**
 * Provider 调用日志（报告 8.9）。
 * <p>不记录密钥与音频内容；指纹只允许记录哈希前缀，日志中不出现原文。
 * 每行对应一次真实外部调用；{@code callCount} 恒为 1，{@code outcome} 为空表示非外部调用（缓存命中/熔断跳过）。</p>
 */
public record ProviderCallLog(String traceId,
                              String taskId,
                              String provider,
                              ProviderCapability capability,
                              ProviderCallOutcome outcome,
                              String inputType,
                              int requestUnits,
                              int callCount,
                              Integer httpStatus,
                              String providerErrorCode,
                              ProviderErrorCode normalizedErrorCode,
                              int retryCount,
                              Duration retryAfter,
                              long latencyMs,
                              String fromProvider,
                              String toProvider,
                              String switchReason,
                              BigDecimal estimatedCost,
                              boolean cacheHit,
                              Instant occurredAt) {
}
