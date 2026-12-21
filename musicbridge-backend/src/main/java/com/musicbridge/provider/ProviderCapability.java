package com.musicbridge.provider;

/**
 * Provider 能力维度，与报告 8.1 的 interface 分层一致。
 */
public enum ProviderCapability {
    RECOGNITION,
    METADATA,
    LYRICS,
    TRANSLATION,
    TRANSLITERATION,
    /**
     * 试听能力（M2）：只描述"能否给出 30 秒试听片段"，
     * 与 METADATA 共用同一套启用/优先级/限流/熔断/预算治理，不绕过 Registry。
     */
    PREVIEW
}
