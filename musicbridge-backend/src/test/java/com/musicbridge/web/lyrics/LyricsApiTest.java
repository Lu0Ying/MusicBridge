package com.musicbridge.web.lyrics;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.lyrics.LyricsAvailability;
import com.musicbridge.lyrics.LyricsService;
import com.musicbridge.provider.lyrics.LyricLineDTO;
import com.musicbridge.security.AuthFilter;
import com.musicbridge.security.ResourceNotFoundException;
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

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 歌词接口：认证、可用/不可用响应结构、404 与参数校验。
 */
class LyricsApiTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");
    private static final String RECORDING_ID = "22222222-2222-4222-8222-222222222222";

    private LyricsService service;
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
        service = mock(LyricsService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new LyricsController(service))
                .setControllerAdvice(new ApiExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper),
                        new StringHttpMessageConverter(StandardCharsets.UTF_8))
                .addFilters(new AuthFilter(sessionService, objectMapper))
                .build();
    }

    @Test
    void requiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/recordings/" + RECORDING_ID + "/lyrics"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void returnsSyncedLyricsForAuthenticatedUser() throws Exception {
        when(service.get("local-user", RECORDING_ID, null, null))
                .thenReturn(LyricsAvailability.available(RECORDING_ID, "lyrics-1", "lrclib", "1",
                        "zh-CN", "plain", List.of(new LyricLineDTO(1, 0, null, "故事的小黄花"))));

        mockMvc.perform(get("/api/v1/recordings/" + RECORDING_ID + "/lyrics")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.synced").value(true))
                .andExpect(jsonPath("$.source").value("lrclib"))
                .andExpect(jsonPath("$.lines[0].text").value("故事的小黄花"))
                .andExpect(jsonPath("$.lines[0].startMs").value(0));
    }

    @Test
    void unavailableResponseStillReturns200WithReason() throws Exception {
        when(service.get("local-user", RECORDING_ID, "zh-TW", true))
                .thenReturn(LyricsAvailability.unavailable(RECORDING_ID, "NO_LYRICS", "未找到匹配歌词", null));

        mockMvc.perform(get("/api/v1/recordings/" + RECORDING_ID + "/lyrics")
                        .param("language", "zh-TW")
                        .param("preferSynced", "true")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.reason").value("NO_LYRICS"))
                .andExpect(jsonPath("$.synced").value(false));
    }

    @Test
    void libraryNotFoundReturns404AndMalformedReturns400() throws Exception {
        when(service.get("local-user", RECORDING_ID, null, null))
                .thenThrow(new ResourceNotFoundException("曲目不存在"));
        mockMvc.perform(get("/api/v1/recordings/" + RECORDING_ID + "/lyrics")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        when(service.get(eq("local-user"), eq("bad"), eq(null), eq(null)))
                .thenThrow(new InvalidRequestException("recordingId 格式非法"));
        mockMvc.perform(get("/api/v1/recordings/bad/lyrics")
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
