package com.musicbridge.metadata.fusion;

/**
 * 字段级冲突记录：说明"另一个来源给了什么、为什么没被采用"。
 * <p>只记录真实发生的分歧，不记录"某个来源没有这个字段"。</p>
 */
public record FusionConflict(String field, Object chosen, Object rejected, String source, String reason) {
}
