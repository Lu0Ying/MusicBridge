package com.musicbridge.provider.acrcloud;

/**
 * ACRCloud 识别端点端口：只负责签名与 multipart 传输，不做重试或日志。
 */
public interface AcrCloudApiClient {

    AcrCloudApiResponse upload(String accessKey, String accessSecret,
                               String fileName, String contentType, byte[] audio);
}
