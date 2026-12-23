package com.musicbridge.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * M6 下载配置：单文件上限、连接/读取超时、下载来源引用有效期。
 * 仅保存元数据与转发字节流，不落盘音乐文件。
 */
@ConfigurationProperties(prefix = "musicbridge.download")
public class DownloadProperties {

    /** 单个音乐文件最大字节数，默认 300 MB */
    private long maxFileBytes = 314_572_800L;

    private int connectTimeoutMs = 5000;

    private int readTimeoutMs = 15000;

    /** 来源解析结果在进程内保留时间，客户端只能使用未过期的 sourceId 创建任务 */
    private Duration sourceTtl = Duration.ofMinutes(15);

    public long getMaxFileBytes() {
        return maxFileBytes;
    }

    public void setMaxFileBytes(long maxFileBytes) {
        this.maxFileBytes = maxFileBytes;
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

    public Duration getSourceTtl() {
        return sourceTtl;
    }

    public void setSourceTtl(Duration sourceTtl) {
        this.sourceTtl = sourceTtl;
    }
}
