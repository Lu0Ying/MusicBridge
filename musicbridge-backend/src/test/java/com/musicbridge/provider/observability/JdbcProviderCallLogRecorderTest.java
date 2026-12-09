package com.musicbridge.provider.observability;

import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.error.ProviderErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * provider_call_log 写入：字段映射、非调用事件跳过、写入失败不抛出。
 * 使用捕获式 JdbcTemplate，不连接数据库。
 */
class JdbcProviderCallLogRecorderTest {

    @Test
    void persistsRealCallWithNullCost() {
        CapturingJdbcTemplate jdbcTemplate = new CapturingJdbcTemplate();
        JdbcProviderCallLogRecorder recorder = new JdbcProviderCallLogRecorder(jdbcTemplate);

        recorder.record(log(ProviderCallOutcome.SUCCESS, null, false));

        assertEquals(1, jdbcTemplate.calls.size());
        Object[] args = jdbcTemplate.calls.get(0);
        assertEquals("trace-log-1", args[1]);
        assertEquals("task-log-1", args[2]);
        assertEquals("primary", args[3]);
        assertEquals("RECOGNITION", args[4]);
        assertEquals("SUCCESS", args[5]);
        assertEquals(1, args[8]);
        assertNull(args[18], "成本未知时必须写 NULL，不得估算");
        assertEquals(false, args[19]);
    }

    @Test
    void skipsCacheHitAndNonCallRecords() {
        CapturingJdbcTemplate jdbcTemplate = new CapturingJdbcTemplate();
        JdbcProviderCallLogRecorder recorder = new JdbcProviderCallLogRecorder(jdbcTemplate);

        recorder.record(log(null, null, true));
        recorder.record(log(null, null, false));

        assertTrue(jdbcTemplate.calls.isEmpty(), "缓存命中与熔断跳过不是外部调用，不应落库");
    }

    @Test
    void neverThrowsWhenInsertFails() {
        JdbcTemplate failing = new JdbcTemplate() {
            @Override
            public int update(String sql, Object... args) {
                throw new DataAccessResourceFailureException("database unavailable");
            }
        };
        JdbcProviderCallLogRecorder recorder = new JdbcProviderCallLogRecorder(failing);

        assertDoesNotThrow(() -> recorder.record(log(ProviderCallOutcome.FAILURE, null, false)));
    }

    @Test
    void byTraceIdReturnsEmptyForBlankTrace() {
        CapturingJdbcTemplate jdbcTemplate = new CapturingJdbcTemplate();
        JdbcProviderCallLogRecorder recorder = new JdbcProviderCallLogRecorder(jdbcTemplate);

        assertTrue(recorder.byTraceId(" ", 10).isEmpty());
        assertTrue(jdbcTemplate.calls.isEmpty());
    }

    private static ProviderCallLog log(ProviderCallOutcome outcome, java.math.BigDecimal cost, boolean cacheHit) {
        return new ProviderCallLog("trace-log-1", "task-log-1", "primary", ProviderCapability.RECOGNITION,
                outcome, "AUDIO_FINGERPRINT", 1, outcome == null ? 0 : 1, 200, null,
                outcome == ProviderCallOutcome.SUCCESS ? null : ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                0, null, 12, null, null, null, cost, cacheHit, Instant.parse("2026-12-09T00:00:00Z"));
    }

    private static final class CapturingJdbcTemplate extends JdbcTemplate {

        private final List<Object[]> calls = new ArrayList<>();

        @Override
        public int update(String sql, Object... args) {
            calls.add(args);
            return 1;
        }
    }
}
