package com.musicbridge.provider.archive;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Internet Archive HTTP 客户端：检索/元数据解析、许可与受限字段、错误归一（桩响应）。
 */
class RestClientArchiveOrgApiClientTest {

    private static final String BASE = "https://archive.test";
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void parsesSearchHitsAndMetadata() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientArchiveOrgApiClient client = new RestClientArchiveOrgApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("/advancedsearch.php")))
                .andExpect(requestTo(containsString("output=json")))
                .andExpect(requestTo(containsString("mediatype:audio")))
                .andExpect(header("User-Agent", containsString("MusicBridge")))
                .andRespond(withSuccess("""
                        {"response":{"docs":[
                          {"identifier":"item-1","title":"晴天","creator":"周杰伦",
                           "licenseurl":"https://creativecommons.org/licenses/by/4.0/"},
                          {"identifier":"item-2","title":["晴天"],"creator":["周杰伦","方文山"]}
                        ]}}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/metadata/item-1"))
                .andRespond(withSuccess("""
                        {"metadata":{"identifier":"item-1","title":"晴天","creator":["周杰伦"],
                          "licenseurl":"https://creativecommons.org/licenses/by/4.0/",
                          "access-restricted-item":"false"},
                         "files":[
                           {"name":"song.mp3","format":"VBR MP3","size":"12345","source":"derivative"},
                           {"name":"private.flac","format":"Flac","size":999,"private":"true","source":"original"}
                         ]}
                        """, MediaType.APPLICATION_JSON));

        List<ArchiveOrgSearchHit> hits = client.search("晴天", 5);
        assertEquals(2, hits.size());
        assertEquals("item-1", hits.get(0).identifier());
        assertEquals(List.of("周杰伦"), hits.get(0).creators());
        assertEquals(List.of("周杰伦", "方文山"), hits.get(1).creators());

        ArchiveOrgItem item = client.metadata("item-1").orElseThrow();
        server.verify();
        assertEquals("item-1", item.identifier());
        assertEquals("晴天", item.title());
        assertEquals(List.of("周杰伦"), item.creators());
        assertEquals("https://creativecommons.org/licenses/by/4.0/", item.licenseUrl());
        assertFalse(item.accessRestricted());
        assertEquals(2, item.files().size());
        assertEquals(12345L, item.files().get(0).size());
        assertTrue(item.files().get(1).privateFile());
    }

    @Test
    void mapsRateLimitNotFoundAndTemporaryFailures() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientArchiveOrgApiClient client = new RestClientArchiveOrgApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("/advancedsearch.php")))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                        .header("Retry-After", "3").body("{}"));
        server.expect(requestTo(containsString("/advancedsearch.php")))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("boom"));
        server.expect(requestTo(BASE + "/metadata/missing"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        ProviderException limited = assertThrows(ProviderException.class, () -> client.search("晴天", 5));
        assertEquals(ProviderErrorCode.RATE_LIMITED, limited.errorCode());
        assertEquals(Duration.ofSeconds(3), limited.retryAfter());
        ProviderException temporary = assertThrows(ProviderException.class, () -> client.search("晴天", 5));
        assertEquals(ProviderErrorCode.TEMPORARY_UNAVAILABLE, temporary.errorCode());
        assertTrue(client.metadata("missing").isEmpty());
        server.verify();
    }

    @Test
    void invalidShapeIsTemporaryFailure() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientArchiveOrgApiClient client = new RestClientArchiveOrgApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("/advancedsearch.php")))
                .andRespond(withSuccess("{\"unexpected\":true}", MediaType.APPLICATION_JSON));
        ProviderException error = assertThrows(ProviderException.class, () -> client.search("晴天", 5));
        assertEquals(ProviderErrorCode.TEMPORARY_UNAVAILABLE, error.errorCode());
    }
}
