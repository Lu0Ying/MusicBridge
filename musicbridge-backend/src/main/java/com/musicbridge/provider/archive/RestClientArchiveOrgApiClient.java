package com.musicbridge.provider.archive;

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
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Internet Archive 公开接口客户端（免费无 Key）。
 * <p>检索接口只返回候选条目，真正的许可与文件列表必须再读 metadata 接口确认。
 * 429 按 Retry-After 归一，5xx/超时按临时不可用处理，不虚构条目。</p>
 */
@Component
public class RestClientArchiveOrgApiClient implements ArchiveOrgApiClient {

    static final String PROVIDER_ID = "archiveorg";
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 15000;
    private static final String DEFAULT_BASE_URL = "https://archive.org";
    private static final String USER_AGENT = "MusicBridge/0.1 (local desktop music tool)";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String baseUrl;

    @Autowired
    public RestClientArchiveOrgApiClient(ProviderProperties properties, ObjectMapper objectMapper) {
        this(HttpClientSupport.builder(CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS), objectMapper, baseUrlOf(properties));
    }

    RestClientArchiveOrgApiClient(RestClient.Builder builder, ObjectMapper objectMapper, String baseUrl) {
        this.restClient = builder.build();
        this.objectMapper = objectMapper;
        this.baseUrl = trimTrailingSlash(baseUrl);
    }

    static String baseUrlOf(ProviderProperties properties) {
        String configured = properties.settingFor(PROVIDER_ID).getBaseUrl();
        String base = configured == null || configured.isBlank() ? DEFAULT_BASE_URL : configured.trim();
        return trimTrailingSlash(base);
    }

    @Override
    public List<ArchiveOrgSearchHit> search(String title, int rows) {
        if (title == null || title.isBlank()) {
            return List.of();
        }
        String lucene = "mediatype:audio AND licenseurl:* AND title:(\""
                + escapeLucene(title.trim()) + "\")";
        URI uri = UriComponentsBuilder.fromUriString(baseUrl + "/advancedsearch.php")
                .queryParam("q", lucene)
                .queryParam("fl[]", "identifier")
                .queryParam("fl[]", "title")
                .queryParam("fl[]", "creator")
                .queryParam("fl[]", "licenseurl")
                .queryParam("rows", Math.max(1, Math.min(rows, 20)))
                .queryParam("page", 1)
                .queryParam("output", "json")
                .build()
                .encode()
                .toUri();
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
            return toSearchHits(objectMapper.readTree(body));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return List.of();
            }
            throw normalize(e);
        } catch (ResourceAccessException e) {
            throw ProviderException.temporary(PROVIDER_ID, "Internet Archive 网络不可达或超时", e);
        } catch (JsonProcessingException e) {
            throw ProviderException.temporary(PROVIDER_ID, "Internet Archive 检索响应无法解析", e);
        }
    }

    @Override
    public Optional<ArchiveOrgItem> metadata(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return Optional.empty();
        }
        String encoded = UriUtils.encodePathSegment(identifier.trim(), StandardCharsets.UTF_8);
        URI uri = URI.create(baseUrl + "/metadata/" + encoded);
        try {
            ResponseEntity<String> response = restClient.get()
                    .uri(uri)
                    .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                    .header(HttpHeaders.USER_AGENT, USER_AGENT)
                    .retrieve()
                    .toEntity(String.class);
            String body = response.getBody();
            if (body == null || body.isBlank()) {
                return Optional.empty();
            }
            return toItem(identifier.trim(), objectMapper.readTree(body));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw normalize(e);
        } catch (ResourceAccessException e) {
            throw ProviderException.temporary(PROVIDER_ID, "Internet Archive 元数据网络不可达或超时", e);
        } catch (JsonProcessingException e) {
            throw ProviderException.temporary(PROVIDER_ID, "Internet Archive 元数据响应无法解析", e);
        }
    }

    private List<ArchiveOrgSearchHit> toSearchHits(JsonNode root) {
        JsonNode docs = root.path("response").path("docs");
        if (!docs.isArray()) {
            throw ProviderException.temporary(PROVIDER_ID, "Internet Archive 检索响应缺少 response.docs", null);
        }
        List<ArchiveOrgSearchHit> hits = new ArrayList<>();
        for (JsonNode doc : docs) {
            String identifier = text(doc, "identifier");
            if (identifier == null || identifier.isBlank()) {
                continue;
            }
            hits.add(new ArchiveOrgSearchHit(identifier, text(doc, "title"), textList(doc.get("creator")),
                    text(doc, "licenseurl")));
        }
        return hits;
    }

    private Optional<ArchiveOrgItem> toItem(String requestedIdentifier, JsonNode root) {
        JsonNode metadata = root.path("metadata");
        if (!metadata.isObject()) {
            throw ProviderException.temporary(PROVIDER_ID, "Internet Archive 元数据响应缺少 metadata", null);
        }
        String identifier = text(metadata, "identifier");
        String title = text(metadata, "title");
        String licenseUrl = text(metadata, "licenseurl");
        boolean restricted = boolValue(metadata.get("access-restricted-item"));
        List<ArchiveOrgFile> files = new ArrayList<>();
        JsonNode filesNode = root.path("files");
        if (filesNode.isArray()) {
            for (JsonNode file : filesNode) {
                String name = text(file, "name");
                if (name == null || name.isBlank()) {
                    continue;
                }
                files.add(new ArchiveOrgFile(name, text(file, "format"),
                        longValue(file.get("size")),
                        boolValue(file.get("private")),
                        text(file, "source")));
            }
        }
        return Optional.of(new ArchiveOrgItem(
                identifier == null || identifier.isBlank() ? requestedIdentifier : identifier,
                title, textList(metadata.get("creator")), licenseUrl, restricted, files));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (value.isTextual()) {
            return value.asText();
        }
        if (value.isNumber() || value.isBoolean()) {
            return value.asText();
        }
        if (value.isArray() && !value.isEmpty() && value.get(0).isTextual()) {
            return value.get(0).asText();
        }
        return null;
    }

    private static List<String> textList(JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode item : node) {
                if (item.isTextual() && !item.asText().isBlank()) {
                    values.add(item.asText().trim());
                }
            }
        } else if (node.isTextual() && !node.asText().isBlank()) {
            values.add(node.asText().trim());
        }
        return values;
    }

    private static boolean boolValue(JsonNode node) {
        if (node == null || node.isNull()) {
            return false;
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        return "true".equalsIgnoreCase(node.asText());
    }

    private static Long longValue(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.asLong();
        }
        if (node.isTextual()) {
            try {
                return Long.parseLong(node.asText().trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String escapeLucene(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private ProviderException normalize(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        if (status == 429) {
            return ProviderException.rateLimited(PROVIDER_ID, "Internet Archive 限流", retryAfter(e));
        }
        if (status == 401 || status == 403) {
            return ProviderException.of(PROVIDER_ID, ProviderErrorCode.PERMISSION_DENIED,
                    "Internet Archive 拒绝访问");
        }
        if (status == 400) {
            return ProviderException.of(PROVIDER_ID, ProviderErrorCode.UNSUPPORTED_INPUT,
                    "Internet Archive 查询参数被拒绝");
        }
        return ProviderException.temporary(PROVIDER_ID, "Internet Archive 返回 " + status, e);
    }

    private Duration retryAfter(RestClientResponseException e) {
        String header = e.getResponseHeaders() == null ? null : e.getResponseHeaders().getFirst("Retry-After");
        if (header == null || header.isBlank()) {
            return Duration.ofSeconds(5);
        }
        try {
            return Duration.ofSeconds(Math.max(1, Long.parseLong(header.trim())));
        } catch (NumberFormatException ignored) {
            return Duration.ofSeconds(5);
        }
    }

    private static String trimTrailingSlash(String value) {
        String trimmed = value == null ? "" : value.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
