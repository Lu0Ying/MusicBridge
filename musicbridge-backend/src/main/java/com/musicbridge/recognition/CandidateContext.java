package com.musicbridge.recognition;

/**
 * 已通过归属校验的"任务 + 候选"二元组。
 * <p>四个候选级端点共用同一套校验链，避免路径每多一个端点就多一套归属判断。</p>
 */
public record CandidateContext(RecognitionTaskRecord task, RecognitionCandidateRecord candidate) {
}
