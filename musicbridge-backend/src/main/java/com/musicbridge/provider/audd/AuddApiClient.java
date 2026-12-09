package com.musicbridge.provider.audd;

/**
 * AudD HTTP 调用端口：只负责一次 multipart 上传并返回原始响应。
 * <p>不重试、不计费、不写调用日志；这些职责属于 {@code ProviderManager}。
 * 测试通过实现该接口注入可控响应，禁止访问真实网络。</p>
 */
public interface AuddApiClient {

    AuddApiResponse upload(String apiToken, String fileName, String contentType, byte[] audio);
}
