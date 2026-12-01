package com.musicbridge.recognition;

/**
 * 识曲任务状态机（契约第五节）。
 * <p>只允许 PENDING → RUNNING → 终态，不允许回退。</p>
 */
public enum RecognitionTaskStatus {

    PENDING,
    RUNNING,
    SUCCEEDED,
    NO_MATCH,
    FAILED,
    CANCELLED;

    public boolean isTerminal() {
        return this != PENDING && this != RUNNING;
    }
}
