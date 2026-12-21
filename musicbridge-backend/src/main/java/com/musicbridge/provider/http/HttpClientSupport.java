package com.musicbridge.provider.http;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * 外部只读接口的 RestClient 构造工具。
 * <p>必须显式设置连接/读取超时：{@code SimpleClientHttpRequestFactory} 默认无超时，
 * 上游不可达时会一直占住调用线程（ProviderManager 的超时只能取消 Future，无法中断阻塞 IO）。</p>
 */
public final class HttpClientSupport {

    private HttpClientSupport() {
    }

    public static RestClient.Builder builder(int connectTimeoutMs, int readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        return RestClient.builder().requestFactory(factory);
    }
}
