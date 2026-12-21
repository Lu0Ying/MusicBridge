package com.musicbridge.provider.preview;

/**
 * 试听不可用原因。对外作为 {@code preview.reason} 直接暴露给桌面端，
 * 因此取值必须稳定、可判定，不能写"网络错误"这类无法分类的描述。
 */
public enum PreviewUnavailableReason {
    /** 上游有该曲目但没有试听片段 */
    NO_PREVIEW_FOUND,
    /** 上游地区内查不到该曲目（注意：单个地区无结果不等于歌曲不存在） */
    REGION_NOT_SUPPORTED,
    /** 上游不可达 / 5xx / 传输失败 */
    PROVIDER_UNREACHABLE,
    /** 上游限流（429） */
    UPSTREAM_LIMITED,
    /** 合规条件未满足，服务端主动关闭试听能力 */
    TERMS_UNVERIFIED
}
