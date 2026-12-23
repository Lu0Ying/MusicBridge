package com.musicbridge.provider.lrclib;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.http.HttpClientSupport;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import java.net.SocketTimeoutException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * LRCLIB Search API 的 RestClient 实现。
 * <p>免费无 Key；遵守其 User-Agent 标识要求，429 按 Retry-After 归一，不记录请求体与歌词内容。</p>
 */
@Component
public class RestClientLrclibApiClient implements LrclibApiClient {

    static final String PROVIDER_ID = "lrclib";
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 10000;
    private static final String DEFAULT_BASE_URL = "https://lrclib.net/api";
    private static final String USER_AGENT = "MusicBridge/0.1 (local desktop music tool)";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String baseUrl;

    @Autowired
    public RestClientLrclibApiClient(ProviderProperties properties, ObjectMapper objectMapper) {
        this(HttpClientSupport.builder(CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS),
                objectMapper, baseUrlOf(properties));
    }

    RestClientLrclibApiClient(RestClient.Builder builder, ObjectMapper objectMapper, String baseUrl) {
        this.restClient = builder.build();
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl;
    }

    private static String baseUrlOf(ProviderProperties properties) {
        String configured = properties.settingFor(PROVIDER_ID).getBaseUrl();
        String base = configured == null || configured.isBlank() ? DEFAULT_BASE_URL : configured.trim();
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    @Override
    public List<LrclibLyrics> search(String trackName, String artistName, String albumName) {
        if (trackName == null || trackName.isBlank()) {
            return List.of();
        }
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(baseUrl + "/search")
                .queryParam("track_name", trackName.trim());
        if (artistName != null && !artistName.isBlank()) {
            builder.queryParam("artist_name", artistName.trim());
        }
        if (albumName != null && !albumName.isBlank()) {
            builder.queryParam("album_name", albumName.trim());
        }
        URI uri = builder.build().encode().toUri();
        try {
            ResponseEntity<String> response = restClient.get()
                    .uri(uri)
                    .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                    .header(HttpHeaders.USER_AGENT, USER_AGENT)
                    .retrieve()
                    .toEntity(String.class);
            String body = response.getBody();
            if (body == null || body.isBlank()) {
                return List.of();
            }
            return toLyrics(objectMapper.readTree(body));
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == 404) {
                return List.of();
            }
            throw normalize(e);
        } catch (ResourceAccessException e) {
            throw temporaryWithCode(e);
        } catch (JsonProcessingException e) {
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                    "LRCLIB 响应无法解析", null, "INVALID_RESPONSE", null, null, e);
        }
    }

    private ProviderException temporaryWithCode(ResourceAccessException e) {
        boolean timeout = e.getCause() instanceof SocketTimeoutException
                || e.getCause() instanceof java.net.SocketException && e.getMessage() != null
                && e.getMessage().toLowerCase().contains("timed out");
        return new ProviderException(PROVIDER_ID, ProviderErrorCode.TEMPORARY_UNAVAILABLE,
                timeout ? "LRCLIB 请求超时" : "LRCLIB 网络不可达", null,
                timeout ? "TIMEOUT" : "NETWORK_ERROR", null, null, e);
    }

    private List<LrclibLyrics> toLyrics(JsonNode root) {
        if (!root.isArray()) {
            throw ProviderException.temporary(PROVIDER_ID, "LRCLIB 响应格式异常", null);
        }
        List<LrclibLyrics> result = new ArrayList<>();
        for (JsonNode node : root) {
            if (!node.isObject()) {
                continue;
            }
            result.add(new LrclibLyrics(
                    node.path("id").isMissingNode() || node.path("id").isNull()
                            ? null : node.path("id").asText(),
                    node.path("trackName").asText(null),
                    node.path("artistName").asText(null),
                    node.path("albumName").asText(null),
                    node.path("duration").isNumber() ? node.path("duration").asInt() : null,
                    node.path("plainLyrics").isTextual() ? node.path("plainLyrics").asText() : null,
                    node.path("syncedLyrics").isTextual() ? node.path("syncedLyrics").asText() : null,
                    node.path("instrumental").asBoolean(false)));
        }
        return result;
    }

    private ProviderException normalize(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        if (status == 429) {
            return ProviderException.rateLimited(PROVIDER_ID, "LRCLIB 限流", retryAfter(e));
        }
        if (status == 400) {
            return ProviderException.of(PROVIDER_ID, ProviderErrorCode.UNSUPPORTED_INPUT,
                    "LRCLIB 查询参数被拒绝");
        }
        if (status == 401 || status == 403) {
            return ProviderException.of(PROVIDER_ID, ProviderErrorCode.PERMISSION_DENIED,
                    "LRCLIB 拒绝访问");
        }
        return ProviderException.temporary(PROVIDER_ID, "LRCLIB 返回 " + status, e);
    }

    private Duration retryAfter(RestClientResponseException e) {
        String header = e.getResponseHeaders() == null ? null : e.getResponseHeaders().getFirst("Retry-After");
        if (header == null || header.isBlank()) {
            return Duration.ofSeconds(1);
        }
        try {
            return Duration.ofSeconds(Math.max(1, Long.parseLong(header.trim())));
        } catch (NumberFormatException ignored) {
            return Duration.ofSeconds(1);
        }
    }
}
