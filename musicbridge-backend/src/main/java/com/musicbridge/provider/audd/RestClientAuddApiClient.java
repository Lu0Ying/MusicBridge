package com.musicbridge.provider.audd;

import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import com.musicbridge.config.ProviderProperties;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * AudD 标准识别接口的 HTTP 实现：multipart/form-data 上传音频文件。
 * <p>端点固定为官方地址，不在仓库内保存任何密钥；429 的 Retry-After 原样返回给上层，
 * 由 {@code ProviderManager} 决定重试或切换。本类不做重试与日志。</p>
 */
@Component
public class RestClientAuddApiClient implements AuddApiClient {

    /** AudD 标准识别端点 */
    static final String ENDPOINT = "https://api.audd.io/";

    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int READ_TIMEOUT_MS = 30_000;

    private final RestClient restClient;
    private final String endpoint;

    @Autowired
    public RestClientAuddApiClient(ProviderProperties properties) {
        this(defaultBuilder(), baseUrlOf(properties));
    }

    /** 供测试绑定 MockRestServiceServer，验证 multipart 编码而不发起真实请求 */
    RestClientAuddApiClient(RestClient.Builder builder) {
        this(builder, ENDPOINT);
    }

    RestClientAuddApiClient(RestClient.Builder builder, String endpoint) {
        this.restClient = builder.build();
        this.endpoint = endpoint == null || endpoint.isBlank() ? ENDPOINT : endpoint;
    }

    static String baseUrlOf(ProviderProperties properties) {
        String baseUrl = properties == null ? null : properties.settingFor("audd").getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            return ENDPOINT;
        }
        return baseUrl.trim();
    }

    private static RestClient.Builder defaultBuilder() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT_MS);
        factory.setReadTimeout(READ_TIMEOUT_MS);
        return RestClient.builder().requestFactory(factory);
    }

    @Override
    public AuddApiResponse upload(String apiToken, String fileName, String contentType, byte[] audio) {
        // 直接组装 form-data：避免 MultipartBodyBuilder 对 reactive-streams 的类依赖
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("api_token", apiToken);
        body.add("return", "timecode,apple_music,spotify,deezer");
        ByteArrayResource file = new ByteArrayResource(audio) {
            @Override
            public String getFilename() {
                return fileName;
            }
        };
        HttpHeaders fileHeaders = new HttpHeaders();
        fileHeaders.setContentType(mediaType(contentType));
        body.add("file", new HttpEntity<>(file, fileHeaders));

        return restClient.post()
                .uri(endpoint)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(body)
                .exchange((request, response) -> new AuddApiResponse(
                        response.getStatusCode().value(),
                        new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8),
                        retryAfter(response.getHeaders().getFirst("Retry-After"))));
    }

    private static MediaType mediaType(String contentType) {
        try {
            return contentType == null ? MediaType.APPLICATION_OCTET_STREAM : MediaType.parseMediaType(contentType);
        } catch (RuntimeException e) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    /** 只解析秒数形式；HTTP-date 或非法值返回 null，由上层使用默认冷却 */
    private static Duration retryAfter(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        try {
            long seconds = Long.parseLong(header.trim());
            return seconds >= 0 ? Duration.ofSeconds(seconds) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
