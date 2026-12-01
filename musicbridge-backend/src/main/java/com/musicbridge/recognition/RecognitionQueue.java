package com.musicbridge.recognition;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 识曲进程内队列：固定 Worker 数 + 有界容量。
 * <p>提交前先用信号量预留容量（队列满返回 429），任务完成后释放；
 * 停机后拒绝新任务（503 SERVICE_UNAVAILABLE）。</p>
 */
@Component
public class RecognitionQueue {

    private static final Logger log = LoggerFactory.getLogger(RecognitionQueue.class);

    private final Semaphore capacity;
    private final ExecutorService workers;
    private final RecognitionWorker worker;
    private final AtomicBoolean accepting = new AtomicBoolean(true);

    public RecognitionQueue(RecognitionProperties properties, RecognitionWorker worker) {
        this.capacity = new Semaphore(properties.getQueueCapacity());
        AtomicInteger index = new AtomicInteger();
        this.workers = Executors.newFixedThreadPool(properties.getWorkerConcurrency(), runnable -> {
            Thread thread = new Thread(runnable, "recognition-worker-" + index.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        this.worker = worker;
    }

    /** 预留一个队列位；队列满或停机时抛出对应业务异常 */
    public void reserve() {
        if (!accepting.get()) {
            throw RecognitionApiException.serviceUnavailable();
        }
        if (!capacity.tryAcquire()) {
            throw RecognitionApiException.queueFull();
        }
    }

    /** 预留后未成功入队时释放 */
    public void release() {
        capacity.release();
    }

    /** 提交任务；执行结束（含异常）自动释放预留位 */
    public void dispatch(String taskId) {
        try {
            workers.execute(() -> {
                try {
                    worker.process(taskId);
                } catch (RuntimeException e) {
                    log.error("识曲任务执行异常 recognitionId={}", taskId, e);
                } finally {
                    capacity.release();
                }
            });
        } catch (RejectedExecutionException e) {
            capacity.release();
            throw RecognitionApiException.serviceUnavailable();
        }
    }

    @PreDestroy
    public void shutdown() {
        accepting.set(false);
        workers.shutdown();
        try {
            if (!workers.awaitTermination(10, TimeUnit.SECONDS)) {
                workers.shutdownNow();
            }
        } catch (InterruptedException e) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
