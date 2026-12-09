package com.musicbridge.web.library;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.library.LibraryEntry;
import com.musicbridge.library.LibraryPage;
import com.musicbridge.library.LibraryRecordingRow;
import com.musicbridge.library.LibraryService;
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
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * `/library/recordings` 接口层：认证、空分页、四层结构、可空关联与分页校验。
 */
class LibraryApiTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    private LibraryService service;
    private MockMvc mockMvc;
    private String token;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        SecurityProperties properties = new SecurityProperties();
        properties.setLocalUserId("local-user");
        properties.setLocalUsername("local");
        properties.setLocalPassword("test-password");
        SessionService sessionService = new SessionService(new EmptySessionRepository(), properties,
                Clock.fixed(NOW, ZoneOffset.UTC));
        token = sessionService.login("local", "test-password").token();
        service = mock(LibraryService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new LibraryController(service))
                .setControllerAdvice(new ApiExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper),
                        new StringHttpMessageConverter(StandardCharsets.UTF_8))
                .addFilters(new AuthFilter(sessionService, objectMapper))
                .build();
    }

    @Test
    void requiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/library/recordings"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void emptyLibraryReturnsEmptyPage() throws Exception {
        when(service.page("local-user", 0, 20)).thenReturn(new LibraryPage(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/v1/library/recordings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.totalPages").value(0));
    }

    @Test
    void fullFourLayerStructureIsReturned() throws Exception {
        LibraryEntry withRelease = new LibraryEntry(row(true), Map.of("MBID", "mb-1"));
        LibraryEntry withoutRelease = new LibraryEntry(row(false), Map.of());
        when(service.page("local-user", 0, 20))
                .thenReturn(new LibraryPage(List.of(withRelease, withoutRelease), 0, 20, 2, 1));

        mockMvc.perform(get("/api/v1/library/recordings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].recording.recordingId").value("rec-1"))
                .andExpect(jsonPath("$.items[0].recording.externalIds.MBID").value("mb-1"))
                .andExpect(jsonPath("$.items[0].work.workId").value("work-1"))
                .andExpect(jsonPath("$.items[0].work.localPlaceholder").value(true))
                .andExpect(jsonPath("$.items[0].releaseTrack.releaseTrackId").value("track-1"))
                .andExpect(jsonPath("$.items[0].release.releaseId").value("release-1"))
                .andExpect(jsonPath("$.items[1].releaseTrack").value(nullValue()))
                .andExpect(jsonPath("$.items[1].release").value(nullValue()));
    }

    @Test
    void userIdOnlyComesFromAuthentication() throws Exception {
        when(service.page(any(), any(), any())).thenReturn(new LibraryPage(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/v1/library/recordings")
                        .param("userId", "attacker")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk());

        verify(service).page(eq("local-user"), eq(0), eq(20));
    }

    @Test
    void invalidPaginationReturns400() throws Exception {
        when(service.page("local-user", -1, 20))
                .thenThrow(new InvalidRequestException("page 不能为负数"));

        mockMvc.perform(get("/api/v1/library/recordings")
                        .param("page", "-1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void nonNumericPageReturns400() throws Exception {
        mockMvc.perform(get("/api/v1/library/recordings")
                        .param("page", "abc")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    private LibraryRecordingRow row(boolean withRelease) {
        return new LibraryRecordingRow(NOW, false, "RECOGNITION", "rec-1", "晴天", List.of("周杰伦"),
                269_000, "ORIGINAL", "work-1", "晴天", null, true,
                withRelease ? "track-1" : null, withRelease ? 1 : null, withRelease ? 3 : null,
                withRelease ? 3 : null, withRelease ? 269_000 : null,
                withRelease ? "release-1" : null, withRelease ? "叶惠美" : null,
                withRelease ? LocalDate.parse("2003-07-31") : null,
                withRelease ? "TW" : null, withRelease ? "OFFICIAL" : null,
                withRelease ? "CD" : null);
    }

    private static final class EmptySessionRepository implements SessionRepository {

        private final java.util.Map<String, SessionRecord> sessions = new java.util.HashMap<>();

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
