package com.musicbridge.preview;

import java.io.Closeable;
import java.io.InputStream;

/**
 * 试听上游的窄接口：只暴露"探测可播放"与"按 Range 打开流"两个动作。
 * <p>刻意不提供"跟随任意 URL"的通用代理能力，URL 只能来自 Provider 的描述符。</p>
 */
public interface PreviewUpstreamClient {

    /** 可用性探测：必须用 GET 读首字节，HEAD 200 不能作为可试听的证据 */
    boolean probe(String url);

    /** 打开上游流；{@code rangeHeader} 为 null 表示整段 */
    UpstreamStream openStream(String url, String rangeHeader);

    /** 上游响应：状态码、协商后的头与可读的响应体（4xx/5xx 时 body 为 null） */
    record UpstreamStream(int status,
                          String contentType,
                          long contentLength,
                          String contentRange,
                          String acceptRanges,
                          InputStream body) implements Closeable {

        @Override
        public void close() {
            if (body != null) {
                try {
                    body.close();
                } catch (java.io.IOException ignored) {
                    // 关闭失败不影响已完成的转发
                }
            }
        }
    }
}
