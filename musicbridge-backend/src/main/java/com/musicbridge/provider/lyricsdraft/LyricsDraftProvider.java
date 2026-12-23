package com.musicbridge.provider.lyricsdraft;

import com.musicbridge.common.RequestContext;
import com.musicbridge.provider.MusicProvider;

/**
 * M7 原创歌词草稿生成 Provider 抽象：与具体模型厂商解耦，由配置指定兼容服务。
 */
public interface LyricsDraftProvider extends MusicProvider {

    LyricsDraftResult generate(LyricsDraftRequest request, RequestContext ctx);
}
