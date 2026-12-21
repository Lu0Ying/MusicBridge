package com.musicbridge.metadata.enrich;

/**
 * 封面可用性描述（enrich 响应里的 {@code cover} 段）。
 * <p>{@code url} 永远是后端相对路径，不含任何第三方地址；不可用时各字段显式为 null。</p>
 */
public record CoverDescriptor(boolean available, String url, Integer size, String source, String reason) {

    public static CoverDescriptor unavailable(String reason) {
        return new CoverDescriptor(false, null, null, null, reason);
    }
}
