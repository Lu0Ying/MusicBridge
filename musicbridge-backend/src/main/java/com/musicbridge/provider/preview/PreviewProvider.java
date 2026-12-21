package com.musicbridge.provider.preview;

import com.musicbridge.common.RequestContext;
import com.musicbridge.provider.MusicProvider;

/**
 * 试听能力 Provider。
 * <p>"查不到试听"必须表达为 {@link PreviewDescriptor#unavailable} 正常返回，
 * 只有传输失败/限流才抛 ProviderException，交给统一编排做冷却与记账。</p>
 */
public interface PreviewProvider extends MusicProvider {

    PreviewDescriptor describe(PreviewQuery query, RequestContext ctx);
}
