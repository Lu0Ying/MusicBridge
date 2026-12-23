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
    PREVIEW,

    /**
     * 合法完整文件获取能力（M6）：Provider 只有在许可与文件公开可下载均确认时才返回来源。
     * 试听、商店页与完整下载是不同能力，不能互相冒充。
     */
    DOWNLOAD,

    /**
     * M7 原创歌词草稿生成能力：默认关闭，必须由用户主动触发，输出只能作为 AI_DRAFT 草稿。
     */
    LYRICS_GENERATION
}
