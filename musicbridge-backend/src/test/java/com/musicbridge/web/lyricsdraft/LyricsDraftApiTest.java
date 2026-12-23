package com.musicbridge.web.lyricsdraft;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.lyricsdraft.LyricsDraftApiException;
import com.musicbridge.lyricsdraft.LyricsDraftPage;
import com.musicbridge.lyricsdraft.LyricsDraftService;
import com.musicbridge.lyricsdraft.LyricsDraftView;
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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * M7 歌词草稿接口：认证、显式生成、CRUD 与统一错误结构。
 */
class LyricsDraftApiTest {

    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");
    private static final String DRAFT_ID = "55555555-5555-4555-8555-555555555555";
    private static final String RECORDING_ID = "22222222-2222-4222-8222-222222222222";

    private LyricsDraftService service;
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
        service = mock(LyricsDraftService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new LyricsDraftController(service))
                .setControllerAdvice(new ApiExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper),
                        new StringHttpMessageConverter(StandardCharsets.UTF_8))
                .addFilters(new AuthFilter(sessionService, objectMapper))
                .build();
    }

    @Test
    void requiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/lyrics-drafts")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/lyrics-drafts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"theme\":\"雨夜\",\"targetLanguage\":\"zh-CN\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/api/v1/lyrics-drafts/" + DRAFT_ID))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void generateReturnsIndependentAiDraftAndDoesNotExposeKey() throws Exception {
        when(service.generate(eq("local-user"), any())).thenReturn(draft());
        mockMvc.perform(post("/api/v1/lyrics-drafts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"recordingId\":\"" + RECORDING_ID
                                + "\",\"theme\":\"雨夜归途\",\"targetLanguage\":\"zh-CN\","
                                + "\"mood\":\"安静\",\"style\":\"民谣\",\"structure\":\"主歌/副歌\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.draftId").value(DRAFT_ID))
                .andExpect(jsonPath("$.type").value("AI_DRAFT"))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.content").value("原创歌词草稿"))
                .andExpect(jsonPath("$.apiKey").doesNotExist());
    }

    @Test
    void listGetPatchAndDelete() throws Exception {
        when(service.list("local-user", 0, 20, RECORDING_ID))
                .thenReturn(new LyricsDraftPage(List.of(draft()), 0, 20, 1, 1));
        when(service.get("local-user", DRAFT_ID)).thenReturn(draft());
        when(service.update("local-user", DRAFT_ID, "修改后的草稿"))
                .thenReturn(new LyricsDraftView(DRAFT_ID, RECORDING_ID, "AI_DRAFT", "EDITED",
                        "修改后的草稿", "zh-CN", "openai-compatible", "test-model", "雨夜归途",
                        "安静", "民谣", "主歌/副歌", NOW, NOW));

        mockMvc.perform(get("/api/v1/lyrics-drafts")
                        .param("recordingId", RECORDING_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].draftId").value(DRAFT_ID))
                .andExpect(jsonPath("$.items[0].type").value("AI_DRAFT"))
                .andExpect(jsonPath("$.totalElements").value(1));
        mockMvc.perform(get("/api/v1/lyrics-drafts/" + DRAFT_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("原创歌词草稿"));
        mockMvc.perform(patch("/api/v1/lyrics-drafts/" + DRAFT_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"修改后的草稿\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("EDITED"))
                .andExpect(jsonPath("$.content").value("修改后的草稿"));
        mockMvc.perform(delete("/api/v1/lyrics-drafts/" + DRAFT_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNoContent());
    }

    @Test
    void disabledOrRateLimitedErrorsUseUnifiedErrorStructure() throws Exception {
        when(service.generate(eq("local-user"), any()))
                .thenThrow(new LyricsDraftApiException(org.springframework.http.HttpStatus.FORBIDDEN,
                        "AI_FEATURE_DISABLED", "AI 歌词草稿生成功能未启用，请先在设置中主动开启。"));
        mockMvc.perform(post("/api/v1/lyrics-drafts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"theme\":\"雨夜\",\"targetLanguage\":\"zh-CN\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AI_FEATURE_DISABLED"))
                .andExpect(jsonPath("$.message").value("AI 歌词草稿生成功能未启用，请先在设置中主动开启。"))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.source").value("ai-lyrics"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        when(service.generate(eq("local-user"), any()))
                .thenThrow(new LyricsDraftApiException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS,
                        "AI_RATE_LIMITED", "模型服务请求过于频繁，请稍后重试。",
                        Map.of("retryAfterSeconds", 7)));
        mockMvc.perform(post("/api/v1/lyrics-drafts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"theme\":\"雨夜\",\"targetLanguage\":\"zh-CN\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("AI_RATE_LIMITED"))
                .andExpect(jsonPath("$.retryable").value(true))
                .andExpect(jsonPath("$.details.retryAfterSeconds").value(7));
    }

    @Test
    void notFoundAndValidationUseStableCodes() throws Exception {
        when(service.get("local-user", DRAFT_ID))
                .thenThrow(new LyricsDraftApiException(org.springframework.http.HttpStatus.NOT_FOUND,
                        "AI_DRAFT_NOT_FOUND", "歌词草稿不存在或不属于当前用户。"));
        mockMvc.perform(get("/api/v1/lyrics-drafts/" + DRAFT_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("AI_DRAFT_NOT_FOUND"))
                .andExpect(jsonPath("$.retryable").value(false));

        when(service.update("local-user", "bad", "x"))
                .thenThrow(new com.musicbridge.web.InvalidRequestException("draftId 格式非法"));
        mockMvc.perform(patch("/api/v1/lyrics-drafts/bad")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.retryable").value(false));
    }

    private static LyricsDraftView draft() {
        return new LyricsDraftView(DRAFT_ID, RECORDING_ID, "AI_DRAFT", "DRAFT", "原创歌词草稿",
                "zh-CN", "openai-compatible", "test-model", "雨夜归途", "安静", "民谣",
                "主歌/副歌", NOW, NOW);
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
