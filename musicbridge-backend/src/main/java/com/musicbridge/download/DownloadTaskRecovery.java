package com.musicbridge.download;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * 进程重启恢复：下载流只在进程内转发，无法跨重启续传，未结束任务统一置为 FAILED(INTERRUPTED)。
 */
@Component
public class DownloadTaskRecovery implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DownloadTaskRecovery.class);

    private final DownloadTaskRepository repository;
    private final Clock clock;

    public DownloadTaskRecovery(DownloadTaskRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        int interrupted = repository.markInterrupted(clock.instant());
        if (interrupted > 0) {
            log.warn("重启后已将 {} 个未结束下载任务置为 FAILED(INTERRUPTED)", interrupted);
        }
    }
}
