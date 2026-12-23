package com.musicbridge.provider.download;

import com.musicbridge.common.RequestContext;
import com.musicbridge.provider.MusicProvider;

import java.util.List;

/**
 * 合法完整文件能力 Provider。
 * <p>没有匹配或没有明确允许下载的文件时返回空列表，不伪造来源；
 * 只有传输/限流失败才抛统一 ProviderException 交给 ProviderManager 治理。</p>
 */
public interface DownloadProvider extends MusicProvider {

    List<DownloadSourceDescriptor> search(DownloadQuery query, RequestContext ctx);
}
