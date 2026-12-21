package com.musicbridge.provider.musicbrainz;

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
 * MusicBrainz Web Service /ws/2 的 RestClient 实现。
 * <p>只使用 recording 的检索/查询接口；不写库、不批量、不重试。
 * 请求必须带可识别的 User-Agent（MusicBrainz 要求）。</p>
 */
@Component
public class RestClientMusicBrainzApiClient implements MusicBrainzApiClient {

    static final String PROVIDER_ID = "musicbrainz";
    private static final String USER_AGENT = "MusicBridge/0.1 ( https://github.com/Lu0Ying/MusicBridge )";
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 10000;
    private static final int SEARCH_LIMIT = 5;

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String baseUrl;

    /**
     * 容器注入用构造器。本类另有一个包级可见的测试构造器，
     * 两个构造器并存时 Spring 不会自动挑选，必须显式标注 @Autowired。
     */
    @Autowired
    public RestClientMusicBrainzApiClient(ProviderProperties properties, ObjectMapper objectMapper) {
        this(HttpClientSupport.builder(CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS),
                objectMapper, baseUrlOf(properties));
    }

    RestClientMusicBrainzApiClient(RestClient.Builder builder, ObjectMapper objectMapper, String baseUrl) {
        this.restClient = builder.build();
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl;
    }

    private static String baseUrlOf(ProviderProperties properties) {
        String configured = properties.settingFor(PROVIDER_ID).getBaseUrl();
        String base = configured == null || configured.isBlank()
                ? "https://musicbrainz.org/ws/2" : configured.trim();
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    @Override
    public MusicBrainzRecording fetchRecordingByMbid(String mbid) {
        if (mbid == null || mbid.isBlank()) {
            return null;
        }
        JsonNode node = get("/recording/{mbid}?inc=artist-credits+releases+isrcs&fmt=json", mbid);
        return node == null ? null : toRecording(node);
    }

    @Override
    public MusicBrainzRecording searchRecordingByIsrc(String isrc) {
        if (isrc == null || isrc.isBlank()) {
            return null;
        }
        JsonNode node = get("/recording?query={query}&fmt=json&limit={limit}",
                "isrc:" + escape(isrc.trim()), SEARCH_LIMIT);
        return firstRecording(node);
    }

    @Override
    public MusicBrainzRecording searchRecording(String title, List<String> artists) {
        if (title == null || title.isBlank()) {
            return null;
        }
        String query = "recording:\"" + escape(title.trim()) + "\"";
        String artist = artists == null ? null : artists.stream()
                .filter(value -> value != null && !value.isBlank())
                .findFirst().orElse(null);
        if (artist != null) {
            query = query + " AND artist:\"" + escape(artist.trim()) + "\"";
        }
        JsonNode node = get("/recording?query={query}&fmt=json&limit={limit}", query, SEARCH_LIMIT);
        return firstRecording(node);
    }

    private MusicBrainzRecording firstRecording(JsonNode node) {
        if (node == null) {
            return null;
        }
        JsonNode recordings = node.path("recordings");
        if (!recordings.isArray() || recordings.isEmpty()) {
            return null;
        }
        MusicBrainzRecording recording = toRecording(recordings.get(0));
        return recording != null && recording.isValid() ? recording : null;
    }

    private JsonNode get(String pathAndQuery, Object... uriVariables) {
        try {
            ResponseEntity<String> response = restClient.get()
                    .uri(baseUrl + pathAndQuery, uriVariables)
                    .header(HttpHeaders.USER_AGENT, USER_AGENT)
                    .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                    .retrieve()
                    .toEntity(String.class);
            String body = response.getBody();
            if (body == null || body.isBlank()) {
                return null;
            }
            return objectMapper.readTree(body);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return null;
            }
            throw normalize(e);
        } catch (ResourceAccessException e) {
            throw ProviderException.temporary(PROVIDER_ID, "MusicBrainz 网络不可达或超时", e);
        } catch (JsonProcessingException e) {
            throw ProviderException.temporary(PROVIDER_ID, "MusicBrainz 响应无法解析", e);
        }
    }

    private ProviderException normalize(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        if (status == 429) {
            return ProviderException.rateLimited(PROVIDER_ID, "MusicBrainz 限流", retryAfter(e));
        }
        if (status == 401 || status == 403) {
            return ProviderException.of(PROVIDER_ID, ProviderErrorCode.AUTH_INVALID, "MusicBrainz 拒绝访问");
        }
        if (status == 400) {
            return ProviderException.of(PROVIDER_ID, ProviderErrorCode.CONFIG_ERROR,
                    "MusicBrainz 查询语法被拒绝");
        }
        return ProviderException.temporary(PROVIDER_ID, "MusicBrainz 返回 " + status, e);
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

    private MusicBrainzRecording toRecording(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        List<String> artists = new ArrayList<>();
        for (JsonNode credit : node.path("artist-credit")) {
            String name = credit.path("name").asText(null);
            if (name == null) {
                name = credit.path("artist").path("name").asText(null);
            }
            if (name != null && !name.isBlank()) {
                artists.add(name);
            }
        }
        List<String> isrcs = new ArrayList<>();
        for (JsonNode isrc : node.path("isrcs")) {
            String value = isrc.asText(null);
            if (value != null && !value.isBlank()) {
                isrcs.add(value);
            }
        }
        List<MusicBrainzReleaseRef> releases = new ArrayList<>();
        for (JsonNode release : node.path("releases")) {
            releases.add(new MusicBrainzReleaseRef(
                    release.path("id").asText(null),
                    release.path("title").asText(null),
                    parseDate(release.path("date").asText(null)),
                    release.path("country").asText(null),
                    release.path("status").asText(null),
                    firstMediumFormat(release),
                    coverArtFlag(release)));
        }
        Long length = node.path("length").isNumber() ? node.path("length").asLong() : null;
        Integer score = node.path("score").isNumber() ? node.path("score").asInt() : null;
        return new MusicBrainzRecording(node.path("id").asText(null),
                node.path("title").asText(null), artists, isrcs, length, releases, score);
    }

    private String firstMediumFormat(JsonNode release) {
        for (JsonNode medium : release.path("media")) {
            String format = medium.path("format").asText(null);
            if (format != null && !format.isBlank()) {
                return format;
            }
        }
        return null;
    }

    /**
     * cover-art-archive.artwork 是布尔标记；缺字段时返回 null（未知），不得当成 false 之外的任何结论。
     */
    private Boolean coverArtFlag(JsonNode release) {
        JsonNode node = release.path("cover-art-archive").path("artwork");
        return node.isBoolean() ? node.asBoolean() : null;
    }

    private LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.length() == 4 ? value + "-01-01"
                : value.length() == 7 ? value + "-01" : value;
        try {
            return LocalDate.parse(normalized);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
