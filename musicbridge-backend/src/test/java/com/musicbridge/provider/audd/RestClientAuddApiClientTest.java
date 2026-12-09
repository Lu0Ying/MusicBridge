package com.musicbridge.provider.audd;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Duration;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * 验证真实 HTTP 客户端把密钥与音频编码进 multipart，并原样返回状态码与 Retry-After。
 * <p>使用 MockRestServiceServer，不发出任何真实网络请求。</p>
 */
class RestClientAuddApiClientTest {

    private static final String FAKE_TOKEN = "test-token-not-real";

    @Test
    void sendsMultipartWithTokenAndParsesRetryAfter() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientAuddApiClient client = new RestClientAuddApiClient(builder);
        server.expect(requestTo(RestClientAuddApiClient.ENDPOINT))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Content-Type", startsWith("multipart/form-data")))
                .andExpect(content().string(containsString("name=\"api_token\"")))
                .andExpect(content().string(containsString(FAKE_TOKEN)))
                .andExpect(content().string(containsString("name=\"file\"")))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                        .header("Retry-After", "7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{}"));

        AuddApiResponse response = client.upload(FAKE_TOKEN, "clip.mp3", "audio/mpeg", new byte[]{1, 2, 3});

        server.verify();
        assertEquals(429, response.statusCode());
        assertEquals(Duration.ofSeconds(7), response.retryAfter());
    }

    @Test
    void returnsServerErrorWithoutThrowing() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientAuddApiClient client = new RestClientAuddApiClient(builder);
        server.expect(requestTo(RestClientAuddApiClient.ENDPOINT))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE)
                        .contentType(MediaType.TEXT_PLAIN)
                        .body("unavailable"));

        AuddApiResponse response = client.upload(FAKE_TOKEN, "clip.mp3", "audio/mpeg", new byte[]{1});

        server.verify();
        assertEquals(503, response.statusCode());
        assertNull(response.retryAfter());
    }
}
