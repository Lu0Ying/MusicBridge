package com.musicbridge.provider.itunes;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * iTunes Search API HTTP 客户端：请求形状、结果映射与错误归一（全部为桩，不发真实请求）。
 */
class RestClientItunesApiClientTest {

    private static final String BASE = "https://itunes.test";
    private static final String SEARCH_JSON = """
            {
              "resultCount": 1,
              "results": [
                {
                  "trackId": 123456789,
                  "trackName": "晴天",
                  "artistName": "周杰倫",
                  "collectionName": "葉惠美",
                  "releaseDate": "2003-07-31T07:00:00Z",
                  "trackTimeMillis": 269746,
                  "artworkUrl100": "https://is1.mzstatic.com/image/thumb/abc/100x100bb.jpg",
                  "previewUrl": "https://audio-ssl.itunes.apple.com/preview/abc.m4a",
                  "country": "TWN",
                  "trackViewUrl": "https://music.apple.com/tw/album/123456789"
                }
              ]
            }
            """;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void parsesTrackFields() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientItunesApiClient client = new RestClientItunesApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("/search")))
                .andExpect(requestTo(containsString("entity=song")))
                .andExpect(requestTo(containsString("country=TW")))
                .andRespond(withSuccess(SEARCH_JSON, MediaType.APPLICATION_JSON));

        List<ItunesTrack> tracks = client.search("晴天 周杰倫", "TW", 5);

        server.verify();
        assertEquals(1, tracks.size());
        ItunesTrack track = tracks.get(0);
        assertEquals("123456789", track.trackId());
        assertEquals("晴天", track.trackName());
        assertEquals("周杰倫", track.artistName());
        assertEquals("葉惠美", track.collectionName());
        assertEquals(LocalDate.of(2003, 7, 31), track.releaseDate());
        assertEquals(269746L, track.durationMs());
        assertTrue(track.artworkUrl100().contains("100x100bb"));
        assertTrue(track.previewUrl().endsWith(".m4a"));
        assertEquals("TWN", track.country());
    }

    @Test
    void emptyResultSetReturnsEmptyList() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientItunesApiClient client = new RestClientItunesApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("/search")))
                .andRespond(withSuccess("{\"resultCount\":0,\"results\":[]}", MediaType.APPLICATION_JSON));

        assertEquals(List.of(), client.search("不存在的歌", "CN", 5));
        server.verify();
    }

    @Test
    void mapsTooManyRequestsWithRetryAfter() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientItunesApiClient client = new RestClientItunesApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("/search")))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "3").body("{}"));

        ProviderException error = assertThrows(ProviderException.class,
                () -> client.search("晴天", "TW", 5));
        assertEquals(ProviderErrorCode.RATE_LIMITED, error.errorCode());
        assertEquals(Duration.ofSeconds(3), error.retryAfter());
    }

    @Test
    void mapsServerErrorToTemporaryFailure() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientItunesApiClient client = new RestClientItunesApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("/search")))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("boom"));

        ProviderException error = assertThrows(ProviderException.class,
                () -> client.search("晴天", "TW", 5));
        assertEquals(ProviderErrorCode.TEMPORARY_UNAVAILABLE, error.errorCode());
    }
}
