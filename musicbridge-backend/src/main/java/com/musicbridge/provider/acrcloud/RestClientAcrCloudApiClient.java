package com.musicbridge.provider.acrcloud;

import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;

/**
 * ACRCloud 识别接口的 HTTP 实现：HMAC-SHA1 签名 + multipart/form-data 上传音频。
 * <p>Host 由 {@code ACRCLOUD_HOST} 提供（可为纯域名或含协议的本地测试地址）；
 * Access Secret 只用于计算签名，绝不放入表单参数、日志或异常。本类不做重试。</p>
 * <p>multipart 由 Spring {@code FormHttpMessageConverter} 编码并自动生成 boundary；
 * {@code sample} 文件部分固定使用 {@code application/octet-stream}，与 ACRCloud 官方 Java 示例一致。
 * 此前直接透传片段的 {@code audio/wav} 会触发 ACRCloud {@code 3002 Invalid http content type}。</p>
 */
@Component
public class RestClientAcrCloudApiClient implements AcrCloudApiClient {

    private static final int CONNECT_TIMEOUT_MS = 5_000;

    private final RestClient restClient;
    private final ProviderProperties properties;
    /** 仅测试构造使用固定端点；生产从 ProviderProperties 动态读取，使设置页保存的 Host 立即生效 */
    private final String fixedEndpoint;
    private final Clock clock;

    @Autowired
    public RestClientAcrCloudApiClient(ProviderProperties properties, Clock clock) {
        this(defaultBuilder(properties.settingFor(AcrCloudRecognitionProvider.PROVIDER_ID).getTimeoutMs()),
                properties, null, clock);
    }

    /** 供测试绑定本地假 HTTP 服务，不访问真实 ACRCloud */
    RestClientAcrCloudApiClient(RestClient.Builder builder, String endpoint, Clock clock) {
        this(builder, null, endpoint, clock);
    }

    private RestClientAcrCloudApiClient(RestClient.Builder builder, ProviderProperties properties,
                                        String fixedEndpoint, Clock clock) {
        this.restClient = builder.build();
        this.properties = properties;
        this.fixedEndpoint = fixedEndpoint;
        this.clock = clock;
    }

    static String endpointOf(String host) {
        // 启动期允许 Host 为空（ACRCloud 默认关闭）；缺 Host 时由 Provider.checkConfig() 禁用并在调用前拦截
        if (host == null || host.isBlank()) {
            return null;
        }
        String trimmed = host.trim();
        if (trimmed.chars().anyMatch(Character::isWhitespace) || trimmed.contains("\r") || trimmed.contains("\n")) {
            throw ProviderException.of(AcrCloudRecognitionProvider.PROVIDER_ID,
                    ProviderErrorCode.CONFIG_ERROR, "ACRCloud Host 格式非法");
        }
        String base = trimmed.startsWith("http://") || trimmed.startsWith("https://")
                ? trimmed.replaceAll("/+$", "")
                : "https://" + trimmed.replaceAll("/+$", "");
        return base + AcrCloudSignature.URI_PATH;
    }

    private static RestClient.Builder defaultBuilder(long timeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT_MS);
        factory.setReadTimeout((int) Math.max(1_000L, Math.min(Integer.MAX_VALUE, timeoutMs)));
        return RestClient.builder().requestFactory(factory);
    }

    @Override
    public AcrCloudApiResponse upload(String accessKey, String accessSecret,
                                      String fileName, String contentType, byte[] audio) {
        String endpoint = currentEndpoint();
        if (endpoint == null || endpoint.isBlank()) {
            throw ProviderException.of(AcrCloudRecognitionProvider.PROVIDER_ID,
                    ProviderErrorCode.CONFIG_ERROR, "缺少 ACRCloud Host");
        }
        long timestamp = clock.instant().getEpochSecond();
        String signature = AcrCloudSignature.sign(accessSecret, accessKey, timestamp);

        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        ByteArrayResource sample = new ByteArrayResource(audio) {
            @Override
            public String getFilename() {
                return fileName;
            }
        };
        HttpHeaders fileHeaders = new HttpHeaders();
        // ACRCloud 官方 Java 示例对 sample 文件部分使用 application/octet-stream，
        // 由服务端按音频魔数识别格式；不要透传 clip 的 audio/wav，否则触发 3002 Invalid http content type
        fileHeaders.setContentType(MediaType.APPLICATION_OCTET_STREAM);
        body.add("sample", new HttpEntity<>(sample, fileHeaders));
        body.add("sample_bytes", Integer.toString(audio.length));
        body.add("access_key", accessKey);
        body.add("data_type", AcrCloudSignature.DATA_TYPE);
        body.add("signature_version", AcrCloudSignature.SIGNATURE_VERSION);
        body.add("timestamp", Long.toString(timestamp));
        body.add("signature", signature);

        return restClient.post()
                .uri(endpoint)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(body)
                .exchange((request, response) -> new AcrCloudApiResponse(
                        response.getStatusCode().value(),
                        new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8),
                        retryAfter(response.getHeaders().getFirst("Retry-After"))));
    }

    private String currentEndpoint() {
        if (fixedEndpoint != null) {
            return fixedEndpoint;
        }
        return endpointOf(properties.settingFor(AcrCloudRecognitionProvider.PROVIDER_ID).getBaseUrl());
    }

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
