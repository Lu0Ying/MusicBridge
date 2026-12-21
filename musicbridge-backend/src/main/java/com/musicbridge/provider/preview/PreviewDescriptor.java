package com.musicbridge.provider.preview;

/**
 * 试听描述符：Provider 对"能否试听"的规范化结论。
 * <p>{@code sourceUrl} 只允许由 Provider 自己从上游响应里取出，
 * 绝不接受客户端输入；{@code reason} 在可用时为 null。</p>
 * <p>{@code region} 记录实际命中的上游地区（iTunes 需要 TW→HK→US 逐地区尝试，
 * 单地区无结果不代表歌曲不存在，必须把真实命中地区回传）。</p>
 */
public record PreviewDescriptor(boolean available,
                                String sourceUrl,
                                String region,
                                Integer durationSeconds,
                                String mimeType,
                                PreviewUnavailableReason reason,
                                String detail) {

    public static PreviewDescriptor available(String sourceUrl, String region,
                                              Integer durationSeconds, String mimeType) {
        return new PreviewDescriptor(true, sourceUrl, region, durationSeconds, mimeType, null, null);
    }

    public static PreviewDescriptor unavailable(PreviewUnavailableReason reason, String detail) {
        return new PreviewDescriptor(false, null, null, null, null, reason, detail);
    }

    public PreviewDescriptor withRegion(String region) {
        return new PreviewDescriptor(available, sourceUrl, region, durationSeconds, mimeType, reason, detail);
    }
}
