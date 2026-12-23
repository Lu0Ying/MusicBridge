package com.musicbridge.web.history;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.recognition.RecognitionHistoryPage;
import com.musicbridge.recognition.RecognitionHistoryRecord;
import com.musicbridge.recognition.RecognitionHistoryService;
import com.musicbridge.security.AuthFilter;
import com.musicbridge.security.SecurityProperties;
import com.musicbridge.security.SessionRecord;
import com.musicbridge.security.SessionRepository;
import com.musicbridge.security.SessionService;
import com.musicbridge.web.ApiExceptionHandler;
import com.musicbridge.web.InvalidRequestException;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 识别历史接口：认证、分页响应、状态与错误码透出。
 */
class RecognitionHistoryApiTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");

    private RecognitionHistoryService service;
    private MockMvc mockMvc;
    private String token;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        SecurityProperties properties = new SecurityProperties();
        properties.setLocalUserId("local-user");
        properties.setLocalUsername("local");
        properties.setLocalPassword("test-password");
        SessionService sessionService = new SessionService(new EmptySessionRepository(), properties,
                Clock.fixed(NOW, ZoneOffset.UTC));
        token = sessionService.login("local", "test-password").token();
        service = mock(RecognitionHistoryService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new RecognitionHistoryController(service))
                .setControllerAdvice(new ApiExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper),
                        new StringHttpMessageConverter(StandardCharsets.UTF_8))
                .addFilters(new AuthFilter(sessionService, objectMapper))
                .build();
    }

    @Test
    void requiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/recognition-history")).andExpect(status().isUnauthorized());
    }

    @Test
    void returnsHistoryPageForAuthenticatedUser() throws Exception {
        when(service.page("local-user", 0, 20, null)).thenReturn(new RecognitionHistoryPage(
                List.of(new RecognitionHistoryRecord("h1", "local-user", "r1", "NO_MATCH", null,
                        null, List.of(), null, "audd", null, NOW)), 0, 20, 1, 1));

        mockMvc.perform(get("/api/v1/recognition-history")
                        .param("userId", "attacker")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].status").value("NO_MATCH"))
                .andExpect(jsonPath("$.items[0].recordingId").value(nullValue()))
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    void invalidStatusReturns400() throws Exception {
        when(service.page(eq("local-user"), eq(0), eq(20), any()))
                .thenThrow(new InvalidRequestException("status 仅支持 SUCCEEDED/NO_MATCH/FAILED"));

        mockMvc.perform(get("/api/v1/recognition-history")
                        .param("status", "PENDING")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    private static final class EmptySessionRepository implements SessionRepository {
        private final Map<String, SessionRecord> sessions = new HashMap<>();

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
