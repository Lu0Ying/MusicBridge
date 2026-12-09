package com.musicbridge.common;

import java.time.Instant;
import java.util.Objects;

/**
 * 单次业务请求的调用上下文。
 * <p>traceId 用于串联调用日志；taskId 用于把 Provider 调用日志关联到异步识曲任务；
 * budget 用于限制单次任务的全局外部调用与切换次数。</p>
 */
public final class RequestContext {

    private final String traceId;
    private final String userId;
    private final String taskId;
    private final CallBudget budget;
    private final Instant createdAt;

    private RequestContext(String traceId, String userId, String taskId, CallBudget budget, Instant createdAt) {
        this.traceId = Objects.requireNonNull(traceId, "traceId");
        this.userId = userId;
        this.taskId = taskId;
        this.budget = Objects.requireNonNull(budget, "budget");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    public static RequestContext withBudget(String userId, int maxCalls, int maxSwitches) {
        return new RequestContext(TraceContext.currentOrNew(), userId, null,
                new CallBudget(maxCalls, maxSwitches), Instant.now());
    }

    /** 异步识曲任务使用：携带任务 ID，便于 provider_call_log 按任务归集。 */
    public static RequestContext withTask(String taskId, String userId, int maxCalls, int maxSwitches) {
        return new RequestContext(TraceContext.currentOrNew(), userId, taskId,
                new CallBudget(maxCalls, maxSwitches), Instant.now());
    }

    public static RequestContext of(String traceId, String userId, CallBudget budget) {
        return new RequestContext(traceId, userId, null, budget, Instant.now());
    }

    public String traceId() {
        return traceId;
    }

    public String userId() {
        return userId;
    }

    public String taskId() {
        return taskId;
    }

    public CallBudget budget() {
        return budget;
    }

    public Instant createdAt() {
        return createdAt;
    }
}
