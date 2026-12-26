package com.musicbridge.error;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.security.AuthFilter;
import com.musicbridge.security.SecurityProperties;
import com.musicbridge.security.SessionRecord;
import com.musicbridge.security.SessionRepository;
import com.musicbridge.security.SessionService;
import com.musicbridge.web.ApiExceptionHandler;
import com.musicbridge.web.library.LibraryController;
import com.musicbridge.library.LibraryService;
import com.musicbridge.library.LocalImportService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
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
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 全链路错误透明化：数据库暂不可用、未知异常安全回退、密钥脱敏与 Provider 错误映射。
 */
class ErrorTransparencyApiTest {

    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");
    private LibraryService service;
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
        service = mock(LibraryService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new LibraryController(service, mock(LocalImportService.class)))
                .setControllerAdvice(new ApiExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper),
                        new StringHttpMessageConverter(StandardCharsets.UTF_8))
                .addFilters(new AuthFilter(sessionService, objectMapper))
                .build();
    }

    @Test
    void databaseUnavailableIsRetryableAndDoesNotLeakSql() throws Exception {
        when(service.page("local-user", 0, 20))
                .thenThrow(new DataAccessResourceFailureException("mysql://secret-host/db down"));
        mockMvc.perform(get("/api/v1/library/recordings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("DATABASE_UNAVAILABLE"))
                .andExpect(jsonPath("$.retryable").value(true))
                .andExpect(jsonPath("$.source").value("database"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(jsonPath("$.message").value("本地数据库暂时不可用，请稍后重试。"));
    }

    @Test
    void unexpectedExceptionReturnsSafeGenericErrorWithoutStackTraceOrSecrets() throws Exception {
        when(service.page(any(), any(), any()))
                .thenThrow(new IllegalStateException("api_key=sk-super-secret /home/alice/private"));
        mockMvc.perform(get("/api/v1/library/recordings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.message").value("服务内部错误，请稍后重试。"))
                .andExpect(jsonPath("$.retryable").value(true))
                .andExpect(jsonPath("$.source").value("backend"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("sk-super-secret"))))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("/home/alice"))));
    }

    @Test
    void providerAuthAndRateLimitErrorsCarryUserReadableMeta() throws Exception {
        when(service.page(any(), any(), any()))
                .thenThrow(new ProviderException("audd", ProviderErrorCode.AUTH_INVALID,
                        "AudD token invalid: Bearer secret-abc", null, "AUTH_STATUS", 401, null, null));
        mockMvc.perform(get("/api/v1/library/recordings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("AUTH_INVALID"))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.source").value("audd"))
                .andExpect(jsonPath("$.details.httpStatus").value(401))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("secret-abc"))));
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
