package com.musicbridge.provider.acrcloud;

/**
 * ACRCloud 识别端点端口：只负责签名与 multipart 传输，不做重试或日志。
 */
public interface AcrCloudApiClient {

    /**
     * @param contentType 片段容器媒体类型；ACRCloud REST 实现按官方 Java 示例固定以
     *                    {@code application/octet-stream} 上传 sample 部分，此参数保留用于接口兼容
     */
    AcrCloudApiResponse upload(String accessKey, String accessSecret,
                               String fileName, String contentType, byte[] audio);
}
