package com.musicbridge.web.recognitions;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.preview.PreviewAvailability;
import com.musicbridge.preview.PreviewCompliance;
import com.musicbridge.preview.PreviewProperties;
import com.musicbridge.preview.PreviewService;
import com.musicbridge.preview.PreviewStreamService;
import com.musicbridge.recognition.RecognitionApiException;
import com.musicbridge.security.AuthFilter;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.security.SecurityProperties;
import com.musicbridge.security.SessionRecord;
import com.musicbridge.security.SessionRepository;
import com.musicbridge.security.SessionService;
import com.musicbridge.web.ApiExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 试听端点 HTTP 契约：鉴权、不可用时的显式 null、响应里不出现第三方域名。
 */
class CandidatePreviewApiTest {

    private static final Instant NOW = Instant.parse("2026-12-21T00:00:00Z");
    private static final String TASK_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String CANDIDATE_ID = "11111111-1111-4111-8111-111111111111";
    private static final String PREVIEW = "/api/v1/recognitions/" + TASK_ID + "/candidates/" + CANDIDATE_ID
            + "/preview";
    private static final String STREAM = PREVIEW + "/stream";

    private PreviewService previewService;
    private PreviewStreamService streamService;
    private MockMvc mockMvc;
    private String token;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .setSerializationInclusion(JsonInclude.Include.NON_NULL);
        SecurityProperties properties = new SecurityProperties();
        properties.setLocalUserId("local-user");
        properties.setLocalUsername("local");
        properties.setLocalPassword("test-password");
        SessionService sessionService = new SessionService(new EmptySessionRepository(), properties,
                Clock.fixed(NOW, ZoneOffset.UTC));
        token = sessionService.login("local", "test-password").token();
        previewService = mock(PreviewService.class);
        streamService = mock(PreviewStreamService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new CandidatePreviewController(previewService),
                        new CandidatePreviewStreamController(streamService))
                .setControllerAdvice(new ApiExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper),
                        new StringHttpMessageConverter(StandardCharsets.UTF_8))
                .addFilters(new AuthFilter(sessionService, objectMapper))
                .build();
    }

    @Test
    void previewRequiresAuthentication() throws Exception {
        mockMvc.perform(get(PREVIEW)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(STREAM)).andExpect(status().isUnauthorized());
    }

    @Test
    void availablePreviewExposesOnlyBackendStreamUrl() throws Exception {
        when(previewService.describe("local-user", TASK_ID, CANDIDATE_ID)).thenReturn(PreviewAvailability.streaming(
                "ITUNES", "TW", 30, "audio/mp4", STREAM, NOW.plusSeconds(900)));

        mockMvc.perform(get(PREVIEW).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.source").value("ITUNES"))
                .andExpect(jsonPath("$.region").value("TW"))
                .andExpect(jsonPath("$.durationSeconds").value(30))
                .andExpect(jsonPath("$.license").value("STREAMING_PREVIEW_ONLY"))
                .andExpect(jsonPath("$.downloadAllowed").value(false))
                .andExpect(jsonPath("$.reason").value(nullValue()))
                .andExpect(jsonPath("$.streamUrl").value(STREAM))
                .andExpect(jsonPath("$.expiresAt").exists())
                .andExpect(content().string(not(containsString("itunes.apple.com"))))
                .andExpect(content().string(not(containsString("audio-ssl"))));
    }

    @Test
    void termsUnverifiedKeepsExplicitNullBusinessFields() throws Exception {
        PreviewProperties defaults = new PreviewProperties();
        when(previewService.describe(any(), any(), any())).thenReturn(PreviewAvailability.unavailable(
                "TERMS_UNVERIFIED", new PreviewCompliance(defaults).unverifiedDetail(), null));

        mockMvc.perform(get(PREVIEW).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.reason").value("TERMS_UNVERIFIED"))
                .andExpect(jsonPath("$.source").value(nullValue()))
                .andExpect(jsonPath("$.region").value(nullValue()))
                .andExpect(jsonPath("$.durationSeconds").value(nullValue()))
                .andExpect(jsonPath("$.mimeType").value(nullValue()))
                .andExpect(jsonPath("$.streamUrl").value(nullValue()))
                .andExpect(jsonPath("$.expiresAt").value(nullValue()))
                .andExpect(jsonPath("$.retryAfterSeconds").value(nullValue()))
                .andExpect(jsonPath("$.detail").value(containsString("STORE_PAGE_LINK_MISSING")))
                .andExpect(jsonPath("$.detail").value(containsString("INDEPENDENT_ENTERTAINMENT_UNCONFIRMED")))
                .andExpect(jsonPath("$.detail").value(not(containsString("STORE_BADGE_NOT_IMPLEMENTED"))))
                .andExpect(jsonPath("$.detail").value(not(containsString("COURTESY_NOTICE_NOT_IMPLEMENTED"))));
    }

    @Test
    void mockCandidateReturns403() throws Exception {
        when(previewService.describe(any(), any(), any()))
                .thenThrow(RecognitionApiException.mockResultNotConfirmable());

        mockMvc.perform(get(PREVIEW).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MOCK_RESULT_NOT_CONFIRMABLE"));
    }

    @Test
    void foreignCandidateReturns404() throws Exception {
        when(previewService.describe(any(), any(), any()))
                .thenThrow(new ResourceNotFoundException("候选不存在"));

        mockMvc.perform(get(PREVIEW).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    void expiredReferenceOnStreamReturns410() throws Exception {
        when(streamService.stream(any(), any(), any(), any()))
                .thenThrow(RecognitionApiException.previewExpired());

        mockMvc.perform(get(STREAM).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("PREVIEW_EXPIRED"));
    }

    @Test
    void busyStreamReturns429() throws Exception {
        when(streamService.stream(any(), any(), any(), any()))
                .thenThrow(RecognitionApiException.previewBusy());

        mockMvc.perform(get(STREAM).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("PREVIEW_BUSY"));
    }

    @Test
    void rangeHeaderIsForwardedToStreamService() throws Exception {
        when(streamService.stream("local-user", TASK_ID, CANDIDATE_ID, "bytes=0-1023"))
                .thenThrow(RecognitionApiException.previewExpired());

        mockMvc.perform(get(STREAM).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(HttpHeaders.RANGE, "bytes=0-1023"))
                .andExpect(status().isGone());
    }

    private static final class EmptySessionRepository implements SessionRepository {

        private final Map<String, SessionRecord> sessions = new java.util.HashMap<>();

        @Override
        public void save(SessionRecord session) {
            sessions.put(session.tokenHash(), session);
        }

        @Override
        public Optional<SessionRecord> findActive(String tokenHash, Instant now) {
            SessionRecord session = sessions.get(tokenHash);
            if (session == null || session.revokedAt() != null || !session.expiresAt().isAfter(now)) {
                return Optional.empty();
            }
            return Optional.of(session);
        }

        @Override
        public boolean revoke(String sessionId, Instant now) {
            return false;
        }
    }
}
