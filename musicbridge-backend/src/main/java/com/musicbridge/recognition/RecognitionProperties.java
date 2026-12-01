package com.musicbridge.recognition;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * 识曲异步执行配置，默认值与 `/recognitions` 冻结契约第六节一致。
 */
@ConfigurationProperties(prefix = "musicbridge.recognition")
public class RecognitionProperties {

    /** Worker 线程数 */
    private int workerConcurrency = 2;

    /** 进程内有界队列容量 */
    private int queueCapacity = 100;

    /** 单用户 PENDING + RUNNING 上限 */
    private int maxActivePerUser = 2;

    /** 单任务总时限（软上限） */
    private long taskTimeoutMs = 60_000L;

    /** 任务与候选保留期 */
    private Duration resultRetention = Duration.ofHours(24);

    /** NO_MATCH 负缓存复用窗口 */
    private Duration noMatchReuseWindow = Duration.ofMinutes(10);

    /** 每日清理任务 cron */
    private String cleanupCron = "0 30 3 * * *";

    /** 单次清理最多处理的任务数 */
    private int cleanupBatchSize = 200;

    public int getWorkerConcurrency() {
        return workerConcurrency;
    }

    public void setWorkerConcurrency(int workerConcurrency) {
        this.workerConcurrency = workerConcurrency;
    }

    public int getQueueCapacity() {
        return queueCapacity;
    }

    public void setQueueCapacity(int queueCapacity) {
        this.queueCapacity = queueCapacity;
    }

    public int getMaxActivePerUser() {
        return maxActivePerUser;
    }

    public void setMaxActivePerUser(int maxActivePerUser) {
        this.maxActivePerUser = maxActivePerUser;
    }

    public long getTaskTimeoutMs() {
        return taskTimeoutMs;
    }

    public void setTaskTimeoutMs(long taskTimeoutMs) {
        this.taskTimeoutMs = taskTimeoutMs;
    }

    public Duration getResultRetention() {
        return resultRetention;
    }

    public void setResultRetention(Duration resultRetention) {
        this.resultRetention = resultRetention;
    }

    public Duration getNoMatchReuseWindow() {
        return noMatchReuseWindow;
    }

    public void setNoMatchReuseWindow(Duration noMatchReuseWindow) {
        this.noMatchReuseWindow = noMatchReuseWindow;
    }

    public String getCleanupCron() {
        return cleanupCron;
    }

    public void setCleanupCron(String cleanupCron) {
        this.cleanupCron = cleanupCron;
    }

    public int getCleanupBatchSize() {
        return cleanupBatchSize;
    }

    public void setCleanupBatchSize(int cleanupBatchSize) {
        this.cleanupBatchSize = cleanupBatchSize;
    }
}
