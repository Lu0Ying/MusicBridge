package com.musicbridge.recognition;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 识曲执行器配置。
 */
@Configuration
public class RecognitionConfiguration {

    /**
     * 包裹单次 `ProviderManager.recognize` 的调用执行器：用虚拟线程承载，
     * 便于 Worker 按任务总时限（60 s）超时中断，而不占用队列 Worker 线程。
     */
    @Bean(destroyMethod = "close")
    public ExecutorService recognitionCallExecutor() {
        return Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("recognition-call-", 0).factory());
    }
}
