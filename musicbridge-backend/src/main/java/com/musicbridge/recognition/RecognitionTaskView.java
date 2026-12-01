package com.musicbridge.recognition;

import java.util.List;

/**
 * 查询任务的聚合视图：任务 + 候选结果。
 */
public record RecognitionTaskView(RecognitionTaskRecord task, List<RecognitionCandidateRecord> candidates) {

    public RecognitionTaskView {
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
    }
}
