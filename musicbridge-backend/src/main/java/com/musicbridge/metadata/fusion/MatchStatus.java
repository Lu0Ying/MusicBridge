package com.musicbridge.metadata.fusion;

/**
 * 匹配等级（对应 M2 契约 §6.1）。
 */
public enum MatchStatus {
    /** S1：可靠标识符（ISRC/MBID）直接命中，0.95 */
    MATCHED,
    /** S2：标题 + 艺人 + 时长联合判定命中，0.75 */
    PARTIAL,
    /** S3：无法确认是同一录音，只用识别结果本身，外部数据一律不采信 */
    UNMATCHED
}
