package com.musicbridge.web.lyrics;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.lyrics.LyricsVariantService;
import com.musicbridge.lyrics.LyricsVariantView;
import com.musicbridge.lyrics.LyricsVariantsResult;
import com.musicbridge.provider.lyrics.LyricLineDTO;
import com.musicbridge.security.AuthFilter;
import com.musicbridge.security.SecurityProperties;
import com.musicbridge.security.SessionRecord;
import com.musicbridge.security.SessionRepository;
import com.musicbridge.security.SessionService;
import com.musicbridge.web.ApiExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 翻译/音译接口：认证、请求参数与响应结构。
 */
class LyricsVariantApiTest {

    private static final Instant NOW = Instant.parse("2026-12-24T00:00:00Z");
    private static final String RECORDING_ID = "22222222-2222-4222-8222-222222222222";

    private LyricsVariantService service;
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
        service = mock(LyricsVariantService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new LyricsVariantController(service))
                .setControllerAdvice(new ApiExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper),
                        new StringHttpMessageConverter(StandardCharsets.UTF_8))
                .addFilters(new AuthFilter(sessionService, objectMapper))
                .build();
    }

    @Test
    void requiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/v1/recordings/" + RECORDING_ID + "/lyrics/translate")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void translateAndTransliterateReturnAlignedLines() throws Exception {
        LyricsVariantView translation = LyricsVariantView.available(RECORDING_ID, "TRANSLATION", "en",
                "argos", null, "orig-1", "Hello", true,
                List.of(new LyricLineDTO(1, 0, null, "Hello")), false, List.of(), false);
        when(service.translate("local-user", RECORDING_ID, "en")).thenReturn(translation);
        LyricsVariantView transliteration = LyricsVariantView.available(RECORDING_ID, "TRANSLITERATION",
                "zh-CN", "icu4j", "PINYIN", "orig-1", "ni hao", true,
                List.of(new LyricLineDTO(1, 0, null, "ni hao")), false, List.of(), true);
        when(service.transliterate("local-user", RECORDING_ID)).thenReturn(transliteration);

        mockMvc.perform(post("/api/v1/recordings/" + RECORDING_ID + "/lyrics/translate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetLanguage\":\"en\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.kind").value("TRANSLATION"))
                .andExpect(jsonPath("$.lines[0].text").value("Hello"))
                .andExpect(jsonPath("$.lines[0].startMs").value(0));

        mockMvc.perform(post("/api/v1/recordings/" + RECORDING_ID + "/lyrics/transliterate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("TRANSLITERATION"))
                .andExpect(jsonPath("$.scheme").value("PINYIN"))
                .andExpect(jsonPath("$.cached").value(true));
    }

    @Test
    void variantsReadOnlyReturnsStoredResults() throws Exception {
        LyricsVariantView translation = LyricsVariantView.available(RECORDING_ID, "TRANSLATION", "en",
                "argos", null, "orig-1", "Hello", true,
                List.of(new LyricLineDTO(1, 0, null, "Hello")), false, List.of(), true);
        when(service.variants(eq("local-user"), eq(RECORDING_ID), eq(null)))
                .thenReturn(new LyricsVariantsResult(translation, null));

        mockMvc.perform(get("/api/v1/recordings/" + RECORDING_ID + "/lyrics/variants")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.translation.provider").value("argos"))
                .andExpect(jsonPath("$.transliteration").doesNotExist());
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
