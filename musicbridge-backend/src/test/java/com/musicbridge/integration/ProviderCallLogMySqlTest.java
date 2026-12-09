package com.musicbridge.integration;

import com.musicbridge.provider.ProviderCapability;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.observability.JdbcProviderCallLogRecorder;
import com.musicbridge.provider.observability.ProviderCallLog;
import com.musicbridge.provider.observability.ProviderCallOutcome;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * provider_call_log 真实 MySQL 往返：任务关联、结果、耗时、调用次数、可空成本与幂等跳过。
 */
@EnabledIfEnvironmentVariable(named = "MB_RUN_MYSQL_IT", matches = "true")
class ProviderCallLogMySqlTest {

    private static final String TASK_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static JdbcTemplate jdbcTemplate;
    private static JdbcProviderCallLogRecorder recorder;

    @BeforeAll
    static void prepareDatabase() {
        String url = requireEnv("MYSQL_TEST_URL");
        String user = requireEnv("MYSQL_TEST_USER");
        String password = System.getenv().getOrDefault("MYSQL_TEST_PASSWORD", "");

        Flyway flyway = Flyway.configure().dataSource(url, user, password)
                .locations("classpath:db/migration")
                .cleanDisabled(false)
                .load();
        flyway.clean();
        flyway.migrate();

        jdbcTemplate = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        recorder = new JdbcProviderCallLogRecorder(jdbcTemplate);
    }

    @BeforeEach
    void clearLogs() {
        jdbcTemplate.update("DELETE FROM provider_call_log");
    }

    @Test
    void persistsSuccessWithNullCostAndTaskId() {
        recorder.record(log("trace-success", ProviderCallOutcome.SUCCESS, null, null, 120, 0));

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT task_id, provider, outcome, call_count, latency_ms, estimated_cost, cache_hit "
                        + "FROM provider_call_log WHERE trace_id = 'trace-success'");
        assertEquals(TASK_ID, row.get("task_id"));
        assertEquals("mock-recognition", row.get("provider"));
        assertEquals("SUCCESS", row.get("outcome"));
        assertEquals(1, ((Number) row.get("call_count")).intValue());
        assertEquals(120, ((Number) row.get("latency_ms")).intValue());
        assertNull(row.get("estimated_cost"), "成本未知必须落 NULL");
        assertEquals(Boolean.FALSE, row.get("cache_hit"));
    }

    @Test
    void persistsNoMatchAndFailureWithCost() {
        recorder.record(log("trace-empty", ProviderCallOutcome.NO_MATCH,
                ProviderErrorCode.NO_MATCH, null, 80, 2));
        recorder.record(log("trace-failure", ProviderCallOutcome.FAILURE,
                ProviderErrorCode.TEMPORARY_UNAVAILABLE, new BigDecimal("0.001500"), 300, 1));

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT outcome, normalized_error_code, retry_count, estimated_cost "
                        + "FROM provider_call_log ORDER BY trace_id");
        assertEquals(2, rows.size());
        assertEquals("NO_MATCH", rows.get(0).get("outcome"));
        assertEquals("NO_MATCH", rows.get(0).get("normalized_error_code"));
        assertEquals(2, ((Number) rows.get(0).get("retry_count")).intValue());
        assertEquals("FAILURE", rows.get(1).get("outcome"));
        assertEquals("TEMPORARY_UNAVAILABLE", rows.get(1).get("normalized_error_code"));
        assertEquals(1, ((Number) rows.get(1).get("retry_count")).intValue());
        assertEquals(0, new BigDecimal("0.001500").compareTo((BigDecimal) rows.get(1).get("estimated_cost")));
    }

    @Test
    void skipsCacheHitAndNonCallRecords() {
        recorder.record(cacheLog("trace-cache"));
        recorder.record(log("trace-circuit", null, null, null, 0, 0));

        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM provider_call_log", Integer.class);
        assertEquals(0, count);
    }

    @Test
    void recentAndByTraceIdRoundTrip() {
        recorder.record(log("trace-a", ProviderCallOutcome.SUCCESS, null, null, 10, 0));
        recorder.record(log("trace-b", ProviderCallOutcome.NO_MATCH, ProviderErrorCode.NO_MATCH, null, 20, 0));

        List<ProviderCallLog> byTrace = recorder.byTraceId("trace-a", 10);
        assertEquals(1, byTrace.size());
        assertEquals(TASK_ID, byTrace.get(0).taskId());
        assertEquals(ProviderCallOutcome.SUCCESS, byTrace.get(0).outcome());
        assertNull(byTrace.get(0).estimatedCost());

        assertEquals(2, recorder.recent(10).size());
        assertEquals(2, recorder.recent(10).stream().mapToInt(ProviderCallLog::callCount).sum(),
                "每行一次真实调用，SUM(call_count) 与实际调用数一致");
    }

    private static ProviderCallLog log(String traceId, ProviderCallOutcome outcome, ProviderErrorCode errorCode,
                                       BigDecimal cost, long latencyMs, int retryCount) {
        return new ProviderCallLog(traceId, TASK_ID, "mock-recognition", ProviderCapability.RECOGNITION,
                outcome, "AUDIO_FINGERPRINT", 1, outcome == null ? 0 : 1, null, null, errorCode,
                retryCount, null, latencyMs, null, null, null, cost, false,
                Instant.parse("2026-12-09T00:00:00Z"));
    }

    private static ProviderCallLog cacheLog(String traceId) {
        return new ProviderCallLog(traceId, TASK_ID, "cache", ProviderCapability.RECOGNITION,
                null, "AUDIO_FINGERPRINT", 1, 0, null, null, null, 0, null, 0,
                null, null, null, null, true, Instant.parse("2026-12-09T00:00:00Z"));
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("缺少环境变量 " + name);
        }
        return value;
    }
}
