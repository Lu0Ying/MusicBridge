package com.musicbridge.provider.lrclib;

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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * LRCLIB HTTP 客户端：请求形状、字段解析与错误归一（桩响应，不发真实请求）。
 */
class RestClientLrclibApiClientTest {

    private static final String BASE = "https://lrclib.test/api";
    private static final String SEARCH_JSON = """
            [
              {
                "id": 123,
                "trackName": "晴天",
                "artistName": "周杰伦",
                "albumName": "叶惠美",
                "duration": 269,
                "instrumental": false,
                "plainLyrics": "故事的小黄花",
                "syncedLyrics": "[00:00.00]故事的小黄花"
              }
            ]
            """;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void searchesAndParsesLyrics() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientLrclibApiClient client = new RestClientLrclibApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("/search")))
                .andExpect(requestTo(containsString("track_name=")))
                .andExpect(requestTo(containsString("artist_name=")))
                .andExpect(header("User-Agent", containsString("MusicBridge")))
                .andRespond(withSuccess(SEARCH_JSON, MediaType.APPLICATION_JSON));

        List<LrclibLyrics> result = client.search("晴天", "周杰伦", "叶惠美");

        server.verify();
        assertEquals(1, result.size());
        LrclibLyrics lyrics = result.get(0);
        assertEquals("123", lyrics.id());
        assertEquals("晴天", lyrics.trackName());
        assertEquals("周杰伦", lyrics.artistName());
        assertEquals("叶惠美", lyrics.albumName());
        assertEquals(269, lyrics.durationSeconds());
        assertEquals("故事的小黄花", lyrics.plainLyrics());
        assertTrue(lyrics.syncedLyrics().contains("00:00.00"));
        assertTrue(lyrics.hasLyrics());
    }

    @Test
    void notFoundReturnsEmptyList() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientLrclibApiClient client = new RestClientLrclibApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("/search")))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertEquals(List.of(), client.search("不存在", null, null));
        server.verify();
    }

    @Test
    void mapsRateLimitWithRetryAfter() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientLrclibApiClient client = new RestClientLrclibApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("/search")))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "2").body("{}"));

        ProviderException error = assertThrows(ProviderException.class,
                () -> client.search("晴天", "周杰伦", null));
        assertEquals(ProviderErrorCode.RATE_LIMITED, error.errorCode());
        assertEquals(Duration.ofSeconds(2), error.retryAfter());
    }

    @Test
    void mapsServerAndBadRequestErrors() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientLrclibApiClient client = new RestClientLrclibApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("/search")))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("boom"));
        server.expect(requestTo(containsString("/search")))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).body("{}"));

        ProviderException serverError = assertThrows(ProviderException.class,
                () -> client.search("晴天", "周杰伦", null));
        assertEquals(ProviderErrorCode.TEMPORARY_UNAVAILABLE, serverError.errorCode());
        ProviderException badRequest = assertThrows(ProviderException.class,
                () -> client.search("晴天", "周杰伦", null));
        assertEquals(ProviderErrorCode.UNSUPPORTED_INPUT, badRequest.errorCode());
    }

    @Test
    void invalidJsonOrShapeIsTemporaryFailure() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientLrclibApiClient client = new RestClientLrclibApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("/search")))
                .andRespond(withSuccess("not-json", MediaType.APPLICATION_JSON));
        server.expect(requestTo(containsString("/search")))
                .andRespond(withSuccess("{\"error\":\"bad\"}", MediaType.APPLICATION_JSON));

        ProviderException jsonError = assertThrows(ProviderException.class,
                () -> client.search("晴天", "周杰伦", null));
        assertEquals(ProviderErrorCode.TEMPORARY_UNAVAILABLE, jsonError.errorCode());
        ProviderException shapeError = assertThrows(ProviderException.class,
                () -> client.search("晴天", "周杰伦", null));
        assertEquals(ProviderErrorCode.TEMPORARY_UNAVAILABLE, shapeError.errorCode());
    }
}
