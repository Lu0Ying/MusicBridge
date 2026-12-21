package com.musicbridge.provider.musicbrainz;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Duration;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * MusicBrainz HTTP 客户端：验证请求形状、JSON 映射与错误归一。
 * <p>全部使用 MockRestServiceServer 桩，不发出任何真实网络请求。</p>
 */
class RestClientMusicBrainzApiClientTest {

    private static final String BASE = "https://mb.test/ws/2";
    private static final String RECORDING_JSON = """
            {
              "id": "a1b2c3d4-0000-0000-0000-000000000001",
              "title": "晴天",
              "length": 269746,
              "score": 100,
              "isrcs": ["TW-K12-03-00001"],
              "artist-credit": [
                {"name": "周杰倫", "artist": {"id": "artist-1", "name": "周杰倫"}}
              ],
              "releases": [
                {"id": "rel-2003", "title": "葉惠美", "date": "2003-07-31", "country": "TW",
                 "status": "Official", "media": [{"format": "CD"}],
                 "cover-art-archive": {"artwork": true, "front": true}},
                {"id": "rel-2005", "title": "十一月的蕭邦", "date": "2005-11-01", "country": "TW",
                 "status": "Official", "media": [{"format": "CD"}],
                 "cover-art-archive": {"artwork": false, "front": false}}
              ]
            }
            """;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void parsesRecordingLookupWithReleasesAndIsrc() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientMusicBrainzApiClient client = new RestClientMusicBrainzApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("/recording/a1b2c3d4-0000-0000-0000-000000000001")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("User-Agent", containsString("MusicBridge")))
                .andRespond(withSuccess(RECORDING_JSON, MediaType.APPLICATION_JSON));

        MusicBrainzRecording recording = client.fetchRecordingByMbid("a1b2c3d4-0000-0000-0000-000000000001");

        server.verify();
        assertNotNull(recording);
        assertEquals("晴天", recording.title());
        assertEquals(java.util.List.of("周杰倫"), recording.artists());
        assertEquals(java.util.List.of("TW-K12-03-00001"), recording.isrcs());
        assertEquals(269746L, recording.lengthMs());
        assertEquals(2, recording.releases().size());
        assertTrue(recording.releases().get(0).hasCoverArt());
        assertEquals(java.time.LocalDate.of(2003, 7, 31), recording.releases().get(0).date());
        assertEquals("CD", recording.releases().get(0).mediumFormat());
    }

    @Test
    void returnsNullWhenRecordingNotfound() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientMusicBrainzApiClient client = new RestClientMusicBrainzApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("/recording/")))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertNull(client.fetchRecordingByMbid("missing-mbid"));
        server.verify();
    }

    @Test
    void returnsNullWhenIsrcSearchHasNoRecordings() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientMusicBrainzApiClient client = new RestClientMusicBrainzApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("isrc")))
                .andRespond(withSuccess("{\"count\":0,\"recordings\":[]}", MediaType.APPLICATION_JSON));

        assertNull(client.searchRecordingByIsrc("TW-K12-03-99999"));
        server.verify();
    }

    @Test
    void searchByTitleAddsArtistConstraint() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientMusicBrainzApiClient client = new RestClientMusicBrainzApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("artist")))
                .andExpect(requestTo(containsString("recording")))
                .andRespond(withSuccess("{\"count\":1,\"recordings\":[" + RECORDING_JSON + "]}",
                        MediaType.APPLICATION_JSON));

        MusicBrainzRecording recording = client.searchRecording("晴天", java.util.List.of("周杰倫"));

        server.verify();
        assertNotNull(recording);
        assertEquals("晴天", recording.title());
    }

    @Test
    void mapsServiceUnavailableToTemporaryFailure() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientMusicBrainzApiClient client = new RestClientMusicBrainzApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("/recording")))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).body("rate limited"));

        ProviderException error = assertThrows(ProviderException.class,
                () -> client.searchRecordingByIsrc("TW-K12-03-00001"));
        assertEquals(ProviderErrorCode.TEMPORARY_UNAVAILABLE, error.errorCode());
        assertEquals("musicbrainz", error.providerId());
    }

    @Test
    void mapsTooManyRequestsWithRetryAfter() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientMusicBrainzApiClient client = new RestClientMusicBrainzApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("/recording")))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "7").body("{}"));

        ProviderException error = assertThrows(ProviderException.class,
                () -> client.searchRecording("晴天", java.util.List.of("周杰倫")));
        assertEquals(ProviderErrorCode.RATE_LIMITED, error.errorCode());
        assertEquals(Duration.ofSeconds(7), error.retryAfter());
    }

    @Test
    void malformedJsonBecomesTemporaryFailureInsteadOfCrash() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientMusicBrainzApiClient client = new RestClientMusicBrainzApiClient(builder, objectMapper, BASE);
        server.expect(requestTo(containsString("/recording")))
                .andRespond(withSuccess("not-json", MediaType.APPLICATION_JSON));

        ProviderException error = assertThrows(ProviderException.class,
                () -> client.searchRecordingByIsrc("TW-K12-03-00001"));
        assertEquals(ProviderErrorCode.TEMPORARY_UNAVAILABLE, error.errorCode());
    }
}
