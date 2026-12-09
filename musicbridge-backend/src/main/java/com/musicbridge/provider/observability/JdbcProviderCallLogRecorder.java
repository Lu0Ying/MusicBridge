package com.musicbridge.provider.observability;

import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.error.ProviderErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * 把真实 Provider 调用写入 {@code provider_call_log}。
 * <p>只持久化真实外部调用（{@code outcome} 非空）：缓存命中与熔断跳过不落库，
 * 从而 {@code SUM(call_count)} 与任务 {@code external_calls} 保持同一口径。
 * 写入失败只告警，绝不影响识曲任务主流程。</p>
 */
@Component
@Primary
public class JdbcProviderCallLogRecorder implements ProviderCallLogRecorder {

    private static final Logger log = LoggerFactory.getLogger(JdbcProviderCallLogRecorder.class);

    private static final String COLUMNS = "trace_id, task_id, provider, capability, outcome, input_type, "
            + "request_units, call_count, http_status, provider_error_code, normalized_error_code, retry_count, "
            + "retry_after_ms, latency_ms, from_provider, to_provider, switch_reason, estimated_cost, cache_hit, "
            + "occurred_at";

    private static final String INSERT_SQL = "INSERT INTO provider_call_log (id, " + COLUMNS + ") "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private final JdbcTemplate jdbcTemplate;

    public JdbcProviderCallLogRecorder(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void record(ProviderCallLog callLog) {
        if (callLog == null || callLog.cacheHit() || callLog.outcome() == null) {
            return;
        }
        try {
            jdbcTemplate.update(INSERT_SQL,
                    UUID.randomUUID().toString(),
                    callLog.traceId(),
                    callLog.taskId(),
                    callLog.provider(),
                    callLog.capability().name(),
                    callLog.outcome().name(),
                    callLog.inputType(),
                    callLog.requestUnits(),
                    callLog.callCount(),
                    callLog.httpStatus(),
                    callLog.providerErrorCode(),
                    callLog.normalizedErrorCode() == null ? null : callLog.normalizedErrorCode().name(),
                    callLog.retryCount(),
                    callLog.retryAfter() == null ? null : (int) callLog.retryAfter().toMillis(),
                    callLog.latencyMs(),
                    callLog.fromProvider(),
                    callLog.toProvider(),
                    callLog.switchReason(),
                    callLog.estimatedCost(),
                    callLog.cacheHit(),
                    Timestamp.from(callLog.occurredAt()));
        } catch (RuntimeException e) {
            // 观测降级：日志写失败不得影响 Provider 调用与识曲任务
            log.warn("Provider 调用日志写入失败 traceId={} provider={} outcome={}",
                    callLog.traceId(), callLog.provider(), callLog.outcome(), e);
        }
    }

    @Override
    public List<ProviderCallLog> recent(int limit) {
        try {
            return jdbcTemplate.query("SELECT " + COLUMNS + " FROM provider_call_log "
                    + "ORDER BY occurred_at DESC LIMIT ?", ROW_MAPPER, safeLimit(limit));
        } catch (RuntimeException e) {
            log.warn("Provider 调用日志查询失败", e);
            return Collections.emptyList();
        }
    }

    @Override
    public List<ProviderCallLog> byTraceId(String traceId, int limit) {
        if (traceId == null || traceId.isBlank()) {
            return Collections.emptyList();
        }
        try {
            return jdbcTemplate.query("SELECT " + COLUMNS + " FROM provider_call_log "
                    + "WHERE trace_id = ? ORDER BY occurred_at DESC LIMIT ?", ROW_MAPPER, traceId, safeLimit(limit));
        } catch (RuntimeException e) {
            log.warn("Provider 调用日志按 trace 查询失败 traceId={}", traceId, e);
            return Collections.emptyList();
        }
    }

    private static int safeLimit(int limit) {
        return Math.max(1, Math.min(limit, 500));
    }

    private static final RowMapper<ProviderCallLog> ROW_MAPPER = (rs, rowNum) -> new ProviderCallLog(
            rs.getString("trace_id"),
            rs.getString("task_id"),
            rs.getString("provider"),
            ProviderCapability.valueOf(rs.getString("capability")),
            toOutcome(rs.getString("outcome")),
            rs.getString("input_type"),
            rs.getInt("request_units"),
            rs.getInt("call_count"),
            rs.getObject("http_status", Integer.class),
            rs.getString("provider_error_code"),
            toErrorCode(rs.getString("normalized_error_code")),
            rs.getInt("retry_count"),
            rs.getObject("retry_after_ms", Integer.class) == null
                    ? null : java.time.Duration.ofMillis(rs.getInt("retry_after_ms")),
            rs.getInt("latency_ms"),
            rs.getString("from_provider"),
            rs.getString("to_provider"),
            rs.getString("switch_reason"),
            rs.getObject("estimated_cost", BigDecimal.class),
            rs.getBoolean("cache_hit"),
            rs.getTimestamp("occurred_at").toInstant());

    private static ProviderCallOutcome toOutcome(String value) {
        return value == null ? null : ProviderCallOutcome.valueOf(value);
    }

    private static ProviderErrorCode toErrorCode(String value) {
        return value == null ? null : ProviderErrorCode.valueOf(value);
    }
}
