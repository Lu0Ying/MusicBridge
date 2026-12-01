package com.musicbridge.recognition;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * 过期识曲任务清理：`expires_at` 到期后物理删除，候选按外键级联删除。
 */
@Component
public class RecognitionCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(RecognitionCleanupJob.class);
    private static final int MAX_BATCHES = 10;

    private final RecognitionRepository repository;
    private final RecognitionProperties properties;
    private final Clock clock;

    public RecognitionCleanupJob(RecognitionRepository repository, RecognitionProperties properties, Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(cron = "${musicbridge.recognition.cleanup-cron:0 30 3 * * *}")
    public void cleanupExpiredTasks() {
        int total = 0;
        for (int i = 0; i < MAX_BATCHES; i++) {
            int deleted = repository.deleteExpired(clock.instant(), properties.getCleanupBatchSize());
            total += deleted;
            if (deleted < properties.getCleanupBatchSize()) {
                break;
            }
        }
        if (total > 0) {
            log.info("已清理过期识曲任务 {} 个", total);
        }
    }
}
