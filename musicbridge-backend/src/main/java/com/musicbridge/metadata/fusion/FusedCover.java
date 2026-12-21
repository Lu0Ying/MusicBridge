package com.musicbridge.metadata.fusion;

/**
 * 封面候选（按优先级排列）。{@code url} 只来自 Provider 的规范化结果，
 * 不接受客户端输入；真正可达性由封面端点取图时验证。
 */
public record FusedCover(String source, String url, Integer size) {
}
