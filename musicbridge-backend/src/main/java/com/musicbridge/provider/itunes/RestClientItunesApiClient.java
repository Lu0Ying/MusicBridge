package com.musicbridge.provider.itunes;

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

import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * iTunes Search API 的 RestClient 实现。
 * <p>Apple 对该接口的建议是约 20 次/分钟；429 带 Retry-After 时按统一策略只重试一次。
 * 不下载、不缓存任何 Promo Content（封面/试听只保存直链，取用时即时请求）。</p>
 */
@Component
public class RestClientItunesApiClient implements ItunesApiClient {

    static final String PROVIDER_ID = "itunes";
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 10000;
    private static final String DEFAULT_BASE_URL = "https://itunes.apple.com";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String baseUrl;

    /**
     * 容器注入用构造器。本类另有一个包级可见的测试构造器，
     * 两个构造器并存时 Spring 不会自动挑选，必须显式标注 @Autowired。
     */
    @Autowired
    public RestClientItunesApiClient(ProviderProperties properties, ObjectMapper objectMapper) {
        this(HttpClientSupport.builder(CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS),
                objectMapper, baseUrlOf(properties));
    }

    RestClientItunesApiClient(RestClient.Builder builder, ObjectMapper objectMapper, String baseUrl) {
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
    public List<ItunesTrack> search(String term, String country, int limit) {
        if (term == null || term.isBlank()) {
            return List.of();
        }
        String target = country == null || country.isBlank() ? "US" : country;
        try {
            ResponseEntity<String> response = restClient.get()
                    .uri(baseUrl + "/search?term={term}&entity=song&limit={limit}&country={country}",
                            term, limit, target)
                    .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                    .retrieve()
                    .toEntity(String.class);
            String body = response.getBody();
            if (body == null || body.isBlank()) {
                return List.of();
            }
            return toTracks(objectMapper.readTree(body));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return List.of();
            }
            throw normalize(e);
        } catch (ResourceAccessException e) {
            throw ProviderException.temporary(PROVIDER_ID, "iTunes 网络不可达或超时", e);
        } catch (JsonProcessingException e) {
            throw ProviderException.temporary(PROVIDER_ID, "iTunes 响应无法解析", e);
        }
    }

    private List<ItunesTrack> toTracks(JsonNode root) {
        JsonNode results = root.path("results");
        if (!results.isArray()) {
            return List.of();
        }
        List<ItunesTrack> tracks = new ArrayList<>();
        for (JsonNode node : results) {
            String trackName = node.path("trackName").asText(null);
            if (trackName == null || trackName.isBlank()) {
                continue;
            }
            tracks.add(new ItunesTrack(
                    node.path("trackId").isNumber() ? String.valueOf(node.path("trackId").asLong()) : null,
                    trackName,
                    node.path("artistName").asText(null),
                    node.path("collectionName").asText(null),
                    parseDate(node.path("releaseDate").asText(null)),
                    node.path("trackTimeMillis").isNumber() ? node.path("trackTimeMillis").asLong() : null,
                    node.path("artworkUrl100").asText(null),
                    node.path("previewUrl").asText(null),
                    node.path("country").asText(null),
                    node.path("trackViewUrl").asText(null)));
        }
        return tracks;
    }

    private ProviderException normalize(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        if (status == 429) {
            return ProviderException.rateLimited(PROVIDER_ID, "iTunes 限流", retryAfter(e));
        }
        if (status == 403 || status == 401) {
            return ProviderException.of(PROVIDER_ID, ProviderErrorCode.PERMISSION_DENIED,
                    "iTunes 拒绝访问");
        }
        if (status == 400) {
            return ProviderException.of(PROVIDER_ID, ProviderErrorCode.CONFIG_ERROR,
                    "iTunes 查询参数被拒绝");
        }
        return ProviderException.temporary(PROVIDER_ID, "iTunes 返回 " + status, e);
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

    private LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.length() >= 10 ? value.substring(0, 10) : value;
        try {
            return LocalDate.parse(normalized);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
