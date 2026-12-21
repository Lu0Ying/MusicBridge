package com.musicbridge.preview;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * 试听相关配置（契约 §4、C1/C2）。
 * <p>没有新增第三方依赖：全部为本地进程内策略。</p>
 */
@ConfigurationProperties(prefix = "musicbridge.preview")
public class PreviewProperties {

    /**
     * 是否已确认满足 Apple Promo Content 的全部条件。
     * <p>默认 false：把"合规"实现成服务端可判断的能力，而不是只在文档里声明。
     * 未确认时试听一律置为不可用（原因 {@code TERMS_UNVERIFIED}），元数据与服务照常。</p>
     */
    private boolean termsVerified = false;

    /** 试听描述符在进程内的存活时间（不落库） */
    private Duration ttl = Duration.ofMinutes(15);

    /** 单次试听响应上限，超过按上游异常处理 */
    private long maxBytes = 2L * 1024 * 1024;

    /** 与 Apple 建连超时（契约 C2：8 秒） */
    private int connectTimeoutMs = 8_000;

    /** 读取超时（契约 C2：20 秒） */
    private int readTimeoutMs = 20_000;

    public boolean isTermsVerified() {
        return termsVerified;
    }

    public void setTermsVerified(boolean termsVerified) {
        this.termsVerified = termsVerified;
    }

    public Duration getTtl() {
        return ttl;
    }

    public void setTtl(Duration ttl) {
        this.ttl = ttl;
    }

    public long getMaxBytes() {
        return maxBytes;
    }

    public void setMaxBytes(long maxBytes) {
        this.maxBytes = maxBytes;
    }

    public int getConnectTimeoutMs() {
        return connectTimeoutMs;
    }

    public void setConnectTimeoutMs(int connectTimeoutMs) {
        this.connectTimeoutMs = connectTimeoutMs;
    }

    public int getReadTimeoutMs() {
        return readTimeoutMs;
    }

    public void setReadTimeoutMs(int readTimeoutMs) {
        this.readTimeoutMs = readTimeoutMs;
    }
}
