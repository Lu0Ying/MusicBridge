package com.musicbridge.recognition;

import com.musicbridge.provider.recognition.RecognitionInputType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;

/**
 * 进程启动恢复（契约 6.3）：
 * <ul>
 *   <li>RUNNING → FAILED(INTERRUPTED_RESTART)，不重放，避免重复外发与重复计费；</li>
 *   <li>RAW_AUDIO 的 PENDING 任务在校验片段与授权后重新入队；</li>
 *   <li>指纹任务的原文只在进程内暂存，重启后无法恢复，统一置 CANCELLED(INTERRUPTED_RESTART)。</li>
 * </ul>
 */
@Component
public class RecognitionRecovery implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(RecognitionRecovery.class);

    private final RecognitionRepository repository;
    private final RecognitionWorker worker;
    private final RecognitionQueue queue;
    private final Clock clock;

    public RecognitionRecovery(RecognitionRepository repository, RecognitionWorker worker,
                               RecognitionQueue queue, Clock clock) {
        this.repository = repository;
        this.worker = worker;
        this.queue = queue;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        Instant now = clock.instant();
        int interrupted = repository.failRunningAfterRestart(now, "INTERRUPTED_RESTART",
                "进程重启时任务处于运行中");
        if (interrupted > 0) {
            log.warn("重启后已将 {} 个 RUNNING 识曲任务置为 FAILED(INTERRUPTED_RESTART)", interrupted);
        }
        for (RecognitionTaskRecord task : repository.findPending()) {
            if (task.inputType() == RecognitionInputType.AUDIO_FINGERPRINT) {
                repository.markTerminal(task.id(), RecognitionTaskStatus.CANCELLED, null, 0,
                        "INTERRUPTED_RESTART", "进程重启后指纹已丢失", 0, 0, now);
                continue;
            }
            if (!worker.rawAudioStillUsable(task, now)) {
                continue;
            }
            try {
                queue.reserve();
            } catch (RecognitionApiException e) {
                log.warn("重启恢复时识别队列已满，剩余 PENDING 任务保留待下次启动处理");
                break;
            }
            queue.dispatch(task.id());
        }
    }
}
