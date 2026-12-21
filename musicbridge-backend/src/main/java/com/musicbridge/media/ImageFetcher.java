package com.musicbridge.media;

/**
 * 图片读取窄接口：便于用桩验证"超时/非图片/超限/307 后不可达"等分支，
 * 且天然限制为"只读一次、不写盘"。
 */
public interface ImageFetcher {

    /** 读取完整图片字节；超过 {@code maxBytes} 抛 {@link CoverFetchException.Kind#TOO_LARGE} */
    FetchedImage fetch(String url, int maxBytes);

    /** 只探测"能否读到首字节"，用于 enrich 阶段判断封面可达性；不等于完整下载 */
    boolean probe(String url);
}
