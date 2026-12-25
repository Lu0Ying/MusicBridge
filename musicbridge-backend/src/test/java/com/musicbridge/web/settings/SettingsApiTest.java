package com.musicbridge.web.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.security.AuthFilter;
import com.musicbridge.security.SecurityProperties;
import com.musicbridge.security.SessionRecord;
import com.musicbridge.security.SessionRepository;
import com.musicbridge.security.SessionService;
import com.musicbridge.settings.SettingsService;
import com.musicbridge.web.ApiExceptionHandler;
import com.musicbridge.web.InvalidRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 设置接口：认证、读取与保存，响应不含密钥字段。
 */
class SettingsApiTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");

    private SettingsService service;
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
        service = mock(SettingsService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new SettingsController(service))
                .setControllerAdvice(new ApiExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper),
                        new StringHttpMessageConverter(StandardCharsets.UTF_8))
                .addFilters(new AuthFilter(sessionService, objectMapper))
                .build();
    }

    @Test
    void requiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/settings")).andExpect(status().isUnauthorized());
    }

    @Test
    void getAndUpdateSettings() throws Exception {
        SettingsService.SettingsView view = new SettingsService.SettingsView(
                new SettingsService.LyricsPreference("zh-CN", true),
                List.of(new SettingsService.ProviderConfigView("audd", "RECOGNITION", false, 100,
                        false, List.of("api-key"), false, null)));
        when(service.get("local-user")).thenReturn(view);
        when(service.update(eq("local-user"), any())).thenReturn(new SettingsService.SettingsView(
                new SettingsService.LyricsPreference("zh-TW", false), view.providers()));

        mockMvc.perform(get("/api/v1/settings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lyrics.language").value("zh-CN"))
                .andExpect(jsonPath("$.providers[0].providerId").value("audd"))
                .andExpect(jsonPath("$.providers[0].apiKey").doesNotExist());

        mockMvc.perform(put("/api/v1/settings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lyrics\":{\"language\":\"zh-TW\",\"preferSynced\":false},"
                                + "\"providers\":[{\"providerId\":\"audd\",\"enabled\":true,\"priority\":90}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lyrics.language").value("zh-TW"));
    }

    @Test
    void updateAcceptsRecognitionApiKeyAndNeverReturnsIt() throws Exception {
        SettingsService.SettingsView view = new SettingsService.SettingsView(
                new SettingsService.LyricsPreference("zh-CN", true),
                List.of(new SettingsService.ProviderConfigView("audd", "RECOGNITION", true, 100,
                        true, List.of(), false, null)));
        when(service.update(eq("local-user"), any())).thenReturn(view);

        mockMvc.perform(put("/api/v1/settings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lyrics\":{\"language\":\"zh-CN\",\"preferSynced\":true},"
                                + "\"recognition\":{\"apiKey\":\"audd-secret\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recognition.apiKey").doesNotExist())
                .andExpect(jsonPath("$.recognition.apiKeyConfigured").value(false));

        ArgumentCaptor<SettingsService.SettingsUpdateRequest> captor =
                ArgumentCaptor.forClass(SettingsService.SettingsUpdateRequest.class);
        org.mockito.Mockito.verify(service).update(eq("local-user"), captor.capture());
        org.junit.jupiter.api.Assertions.assertEquals("audd-secret",
                captor.getValue().recognition().apiKey());
    }

    @Test
    void invalidUpdateReturns400() throws Exception {
        when(service.update(eq("local-user"), any()))
                .thenThrow(new InvalidRequestException("lyrics.language 不能为空"));

        mockMvc.perform(put("/api/v1/settings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lyrics\":{\"language\":\"\",\"preferSynced\":true}}"))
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
