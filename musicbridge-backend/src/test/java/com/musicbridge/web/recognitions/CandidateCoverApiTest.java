package com.musicbridge.web.recognitions;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.media.CoverService;
import com.musicbridge.recognition.CandidateEnrichService;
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
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 封面端点 HTTP 契约：二进制返回、头约束、404/400/502 的区分。
 */
class CandidateCoverApiTest {

    private static final Instant NOW = Instant.parse("2026-12-21T00:00:00Z");
    private static final String TASK_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String CANDIDATE_ID = "11111111-1111-4111-8111-111111111111";
    private static final String PATH = "/api/v1/recognitions/" + TASK_ID + "/candidates/" + CANDIDATE_ID + "/cover";

    private CandidateEnrichService service;
    private MockMvc mockMvc;
    private String token;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper();
        SecurityProperties properties = new SecurityProperties();
        properties.setLocalUserId("local-user");
        properties.setLocalUsername("local");
        properties.setLocalPassword("test-password");
        SessionService sessionService = new SessionService(new EmptySessionRepository(), properties,
                Clock.fixed(NOW, ZoneOffset.UTC));
        token = sessionService.login("local", "test-password").token();
        service = mock(CandidateEnrichService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new CandidateCoverController(service))
                .setControllerAdvice(new ApiExceptionHandler())
                .addFilters(new AuthFilter(sessionService, objectMapper))
                .build();
    }

    @Test
    void coverRequiresAuthentication() throws Exception {
        mockMvc.perform(get(PATH)).andExpect(status().isUnauthorized());
    }

    @Test
    void coverReturnsBinaryWithMandatoryHeaders() throws Exception {
        byte[] bytes = "image-bytes".getBytes(StandardCharsets.UTF_8);
        when(service.loadCover("local-user", TASK_ID, CANDIDATE_ID, 500))
                .thenReturn(new CoverService.CoverImage(bytes, "image/jpeg", "ITUNES"));

        mockMvc.perform(get(PATH).param("size", "500")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_JPEG))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string("X-Cover-Source", "ITUNES"))
                .andExpect(header().string(HttpHeaders.CONTENT_LENGTH, String.valueOf(bytes.length)))
                .andExpect(content().bytes(bytes));

        verify(service).loadCover("local-user", TASK_ID, CANDIDATE_ID, 500);
    }

    @Test
    void missingCoverReturns404() throws Exception {
        when(service.loadCover(any(), any(), any(), any())).thenThrow(RecognitionApiException.coverNotFound());

        mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("COVER_NOT_FOUND"));
    }

    @Test
    void upstreamFailureReturns502() throws Exception {
        when(service.loadCover(any(), any(), any(), any()))
                .thenThrow(RecognitionApiException.coverUpstreamFailed("封面来源暂不可用（已尝试 2 个来源）"));

        mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("COVER_UPSTREAM_FAILED"));
    }

    @Test
    void nonWhitelistedSizeReturns400() throws Exception {
        when(service.loadCover(eq("local-user"), eq(TASK_ID), eq(CANDIDATE_ID), any()))
                .thenThrow(RecognitionApiException.invalidInput("size 仅支持 250 或 500"));

        mockMvc.perform(get(PATH).param("size", "300")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    @Test
    void foreignCandidateReturns404() throws Exception {
        when(service.loadCover(any(), any(), any(), any()))
                .thenThrow(new ResourceNotFoundException("候选不存在"));

        mockMvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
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
