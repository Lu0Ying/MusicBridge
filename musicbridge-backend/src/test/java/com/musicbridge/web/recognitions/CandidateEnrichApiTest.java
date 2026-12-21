package com.musicbridge.web.recognitions;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.metadata.enrich.CandidateEnrichment;
import com.musicbridge.metadata.enrich.CoverDescriptor;
import com.musicbridge.metadata.fusion.FusedMetadata;
import com.musicbridge.metadata.fusion.FusionConflict;
import com.musicbridge.metadata.fusion.MatchStatus;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * enrich 端点 HTTP 契约：鉴权、路径校验、状态码映射，以及"不可用时字段显式为 null"。
 * <p>ObjectMapper 刻意配置成生产环境的 {@code NON_NULL}，用来证明响应 DTO 上的
 * {@code @JsonInclude(ALWAYS)} 真的生效，而不是靠测试环境的默认包含 null。</p>
 */
class CandidateEnrichApiTest {

    private static final Instant NOW = Instant.parse("2026-12-21T00:00:00Z");
    private static final String TASK_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String CANDIDATE_ID = "11111111-1111-4111-8111-111111111111";
    private static final String PATH = "/api/v1/recognitions/" + TASK_ID + "/candidates/" + CANDIDATE_ID
            + "/enrich";

    private CandidateEnrichService service;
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
        service = mock(CandidateEnrichService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new CandidateEnrichController(service))
                .setControllerAdvice(new ApiExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper),
                        new StringHttpMessageConverter(StandardCharsets.UTF_8))
                .addFilters(new AuthFilter(sessionService, objectMapper))
                .build();
    }

    @Test
    void enrichRequiresAuthentication() throws Exception {
        mockMvc.perform(post(PATH)).andExpect(status().isUnauthorized());
    }

    @Test
    void unmatchedCandidateSerializesExplicitNulls() throws Exception {
        when(service.enrich("local-user", TASK_ID, CANDIDATE_ID)).thenReturn(new CandidateEnrichment(
                TASK_ID, CANDIDATE_ID, MatchStatus.UNMATCHED, null,
                new FusedMetadata("晴天", List.of("周杰倫"), null, null, 269_000, null, null, null, null),
                Map.of("title", "RECOGNITION_CANDIDATE"),
                List.of(), new CoverDescriptor(false, null, null, null, "COVER_NOT_FOUND"),
                false, NOW));

        mockMvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recognitionId").value(TASK_ID))
                .andExpect(jsonPath("$.candidateId").value(CANDIDATE_ID))
                .andExpect(jsonPath("$.matchStatus").value("UNMATCHED"))
                .andExpect(jsonPath("$.confidence").value(nullValue()))
                .andExpect(jsonPath("$.metadata.title").value("晴天"))
                .andExpect(jsonPath("$.metadata.album").value(nullValue()))
                .andExpect(jsonPath("$.metadata.releaseDate").value(nullValue()))
                .andExpect(jsonPath("$.metadata.isrc").value(nullValue()))
                .andExpect(jsonPath("$.metadata.recordingMbid").value(nullValue()))
                .andExpect(jsonPath("$.metadata.storePageUrl").value(nullValue()))
                .andExpect(jsonPath("$.cover.available").value(false))
                .andExpect(jsonPath("$.cover.url").value(nullValue()))
                .andExpect(jsonPath("$.cover.reason").value("COVER_NOT_FOUND"))
                .andExpect(jsonPath("$.conflicts").isEmpty())
                .andExpect(jsonPath("$.cached").value(false))
                .andExpect(jsonPath("$.provenance.title").value("RECOGNITION_CANDIDATE"));

        verify(service).enrich("local-user", TASK_ID, CANDIDATE_ID);
    }

    @Test
    void matchedCandidateExposesConflictsAndRelativeCoverUrl() throws Exception {
        when(service.enrich(eq("local-user"), eq(TASK_ID), eq(CANDIDATE_ID))).thenReturn(new CandidateEnrichment(
                TASK_ID, CANDIDATE_ID, MatchStatus.MATCHED, 0.95,
                new FusedMetadata("晴天", List.of("周杰倫"), "葉惠美", LocalDate.of(2003, 7, 31),
                        269_000, "TW-A12-03-00001", "mb-1", "release-1",
                        "https://music.apple.com/tw/album/%E6%99%B4%E5%A4%A9/535824731?i=535824738"),
                Map.of("title", "MUSICBRAINZ", "durationMs", "RECOGNITION_CANDIDATE",
                        "storePageUrl", "ITUNES"),
                List.of(new FusionConflict("album", "葉惠美", "叶惠美", "ITUNES", "SOURCE_PRIORITY")),
                new CoverDescriptor(true,
                        "/api/v1/recognitions/" + TASK_ID + "/candidates/" + CANDIDATE_ID + "/cover?size=500",
                        500, "ITUNES", null),
                true, NOW));

        mockMvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.confidence").value(0.95))
                .andExpect(jsonPath("$.metadata.releaseDate").value("2003-07-31"))
                .andExpect(jsonPath("$.metadata.recordingMbid").value("mb-1"))
                .andExpect(jsonPath("$.metadata.storePageUrl")
                        .value("https://music.apple.com/tw/album/%E6%99%B4%E5%A4%A9/535824731?i=535824738"))
                .andExpect(jsonPath("$.provenance.storePageUrl").value("ITUNES"))
                .andExpect(jsonPath("$.cover.available").value(true))
                .andExpect(jsonPath("$.cover.size").value(500))
                .andExpect(jsonPath("$.cover.source").value("ITUNES"))
                .andExpect(jsonPath("$.cover.reason").value(nullValue()))
                .andExpect(jsonPath("$.conflicts[0].field").value("album"))
                .andExpect(jsonPath("$.conflicts[0].reason").value("SOURCE_PRIORITY"))
                .andExpect(jsonPath("$.cached").value(true));
    }

    @Test
    void invalidPathParametersReturn400() throws Exception {
        when(service.enrich(any(), any(), any()))
                .thenThrow(RecognitionApiException.validationFailed("recognitionId 格式非法"));

        mockMvc.perform(post("/api/v1/recognitions/not-a-uuid/candidates/" + CANDIDATE_ID + "/enrich")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void unknownOrForeignCandidateReturns404() throws Exception {
        when(service.enrich(any(), any(), any()))
                .thenThrow(new ResourceNotFoundException("识别任务不存在"));

        mockMvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void nonSucceededTaskReturns409() throws Exception {
        when(service.enrich(any(), any(), any())).thenThrow(RecognitionApiException.taskNotSucceeded());

        mockMvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isConflict())
                .andExpect(header().doesNotExist(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.code").value("TASK_NOT_SUCCEEDED"));
    }

    @Test
    void mockProviderResultReturns403() throws Exception {
        when(service.enrich(any(), any(), any())).thenThrow(RecognitionApiException.mockResultNotConfirmable());

        mockMvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MOCK_RESULT_NOT_CONFIRMABLE"));
    }

    @Test
    void noMetadataProviderReturns503WithRetryAfter() throws Exception {
        when(service.enrich(any(), any(), any())).thenThrow(RecognitionApiException.metadataUnavailable());

        mockMvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"))
                .andExpect(jsonPath("$.code").value("METADATA_UNAVAILABLE"));
    }

    @Test
    void throttledCandidateReturns429WithRetryAfter() throws Exception {
        when(service.enrich(any(), any(), any()))
                .thenThrow(RecognitionApiException.rateLimited("上游刚刚失败，请 30 秒后重试"));

        mockMvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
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
