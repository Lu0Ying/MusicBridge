package com.musicbridge.web.recognitions;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.catalog.CatalogRepository;
import com.musicbridge.recognition.MusicEventWriter;
import com.musicbridge.recognition.RecognitionApiException;
import com.musicbridge.recognition.RecognitionCandidateRecord;
import com.musicbridge.recognition.RecognitionConfirmResult;
import com.musicbridge.recognition.RecognitionConfirmService;
import com.musicbridge.recognition.RecognitionHistoryService;
import com.musicbridge.recognition.RecognitionRepository;
import com.musicbridge.recognition.RecognitionSubmitResult;
import com.musicbridge.recognition.RecognitionTaskRecord;
import com.musicbridge.recognition.RecognitionTaskService;
import com.musicbridge.recognition.RecognitionTaskStatus;
import com.musicbridge.recognition.RecognitionTaskView;
import com.musicbridge.provider.recognition.RecognitionInputType;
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
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * `/recognitions` 接口层：202/200、轮询头、503 与 400 的区分、NO_MATCH 不映射 404、跨用户 404。
 */
class RecognitionApiTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    private static final String TASK_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String CLIP_ID = "3f1c9b7a-1111-2222-3333-444455556666";
    private static final String CONSENT_ID = "8d2a5c1e-1111-2222-3333-444455556666";
    private static final String CANDIDATE_ID = "11111111-1111-4111-8111-111111111111";
    private static final String RECORDING_ID = "22222222-2222-4222-8222-222222222222";

    private RecognitionTaskService service;
    private RecognitionConfirmService confirmService;
    private MockMvc mockMvc;
    private String token;
    private ObjectMapper objectMapper;
    private SessionService sessionService;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        SecurityProperties properties = new SecurityProperties();
        properties.setLocalUserId("local-user");
        properties.setLocalUsername("local");
        properties.setLocalPassword("test-password");
        sessionService = new SessionService(new EmptySessionRepository(), properties,
                Clock.fixed(NOW, ZoneOffset.UTC));
        token = sessionService.login("local", "test-password").token();
        service = mock(RecognitionTaskService.class);
        confirmService = mock(RecognitionConfirmService.class);
        mockMvc = buildMockMvc(confirmService);
    }

    /** 允许替换确认服务实现，用于验证真实服务经 HTTP 层的响应 */
    private MockMvc buildMockMvc(RecognitionConfirmService target) {
        return MockMvcBuilders.standaloneSetup(new RecognitionController(service, target))
                .setControllerAdvice(new ApiExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper),
                        new StringHttpMessageConverter(StandardCharsets.UTF_8))
                .addFilters(new AuthFilter(sessionService, objectMapper))
                .build();
    }

    @Test
    void submitRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/v1/recognitions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inputType\":\"AUDIO_FINGERPRINT\",\"fingerprint\":\"fingerprint1234567\","
                                + "\"audioDurationSeconds\":10}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void newTaskReturns202WithLocationAndRetryAfter() throws Exception {
        when(service.submit(eq("local-user"), any()))
                .thenReturn(new RecognitionSubmitResult(task(RecognitionTaskStatus.PENDING), false));

        mockMvc.perform(post("/api/v1/recognitions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inputType\":\"AUDIO_FINGERPRINT\",\"fingerprint\":\"fingerprint1234567\","
                                + "\"audioDurationSeconds\":10}"))
                .andExpect(status().isAccepted())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "1"))
                .andExpect(header().string(HttpHeaders.LOCATION, "/api/v1/recognitions/" + TASK_ID))
                .andExpect(jsonPath("$.recognitionId").value(TASK_ID))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.deduplicated").value(false));
    }

    @Test
    void deduplicatedTaskReturns200() throws Exception {
        when(service.submit(eq("local-user"), any()))
                .thenReturn(new RecognitionSubmitResult(task(RecognitionTaskStatus.RUNNING), true));

        mockMvc.perform(post("/api/v1/recognitions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inputType\":\"RAW_AUDIO\",\"clipId\":\"" + CLIP_ID
                                + "\",\"consentId\":\"" + CONSENT_ID + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deduplicated").value(true));
    }

    @Test
    void unavailableProviderReturns503() throws Exception {
        when(service.submit(eq("local-user"), any())).thenThrow(RecognitionApiException.providerUnavailable());

        mockMvc.perform(post("/api/v1/recognitions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inputType\":\"AUDIO_FINGERPRINT\",\"fingerprint\":\"fingerprint1234567\","
                                + "\"audioDurationSeconds\":10}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"))
                .andExpect(jsonPath("$.code").value("PROVIDER_UNAVAILABLE"));
    }

    @Test
    void invalidInputReturns400() throws Exception {
        when(service.submit(eq("local-user"), any()))
                .thenThrow(RecognitionApiException.invalidInput("inputType 不能为空"));

        mockMvc.perform(post("/api/v1/recognitions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    @Test
    void pendingTaskReturnsRetryAfter() throws Exception {
        when(service.get("local-user", TASK_ID))
                .thenReturn(new RecognitionTaskView(task(RecognitionTaskStatus.PENDING), List.of()));

        mockMvc.perform(get("/api/v1/recognitions/" + TASK_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "1"))
                .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void succeededTaskReturnsCandidatesWithoutRetryAfter() throws Exception {
        RecognitionTaskRecord task = new RecognitionTaskRecord(TASK_ID, "local-user",
                RecognitionInputType.AUDIO_FINGERPRINT, null, null, "f".repeat(64), "d", null,
                RecognitionTaskStatus.SUCCEEDED, "mock-recognition", 1, null, null, 1, 0,
                "trace", NOW, NOW, NOW, NOW.plusSeconds(86_400));
        RecognitionCandidateRecord candidate = new RecognitionCandidateRecord("cand-1", TASK_ID, 0,
                "晴天", List.of("周杰伦"), "叶惠美", 269_000, null, new BigDecimal("0.920"),
                Map.of("MBID", "m1"), null, NOW);
        when(service.get("local-user", TASK_ID))
                .thenReturn(new RecognitionTaskView(task, List.of(candidate)));

        mockMvc.perform(get("/api/v1/recognitions/" + TASK_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.providerId").value("mock-recognition"))
                .andExpect(jsonPath("$.candidates[0].title").value("晴天"))
                .andExpect(jsonPath("$.candidates[0].confidence").value(0.92));
    }

    @Test
    void noMatchIsReturnedAs200Not404() throws Exception {
        when(service.get("local-user", TASK_ID)).thenReturn(new RecognitionTaskView(
                task(RecognitionTaskStatus.NO_MATCH), List.of()));

        mockMvc.perform(get("/api/v1/recognitions/" + TASK_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NO_MATCH"))
                .andExpect(jsonPath("$.error").doesNotExist());
    }

    @Test
    void failedTaskReturnsStableCodeWithChineseMessage() throws Exception {
        RecognitionTaskRecord task = new RecognitionTaskRecord(TASK_ID, "local-user",
                RecognitionInputType.RAW_AUDIO, "clip-1", null, null, "d", null,
                RecognitionTaskStatus.FAILED, "audd", 1, "PROVIDER_AUTH_INVALID",
                "Provider 调用失败: AUTH_INVALID", 0, 0, "trace", NOW, NOW, NOW,
                NOW.plusSeconds(86_400));
        when(service.get("local-user", TASK_ID)).thenReturn(new RecognitionTaskView(task, List.of()));

        mockMvc.perform(get("/api/v1/recognitions/" + TASK_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                // code 保持任务表原值不变，message 换成用户可读中文
                .andExpect(jsonPath("$.error.code").value("PROVIDER_AUTH_INVALID"))
                .andExpect(jsonPath("$.error.message").value("识别服务鉴权失败，请检查 API Key 配置"))
                .andExpect(jsonPath("$.error.retryable").value(false));
    }

    @Test
    void otherUsersTaskReturns404() throws Exception {
        when(service.get("local-user", TASK_ID))
                .thenThrow(new ResourceNotFoundException("识别任务不存在"));

        mockMvc.perform(get("/api/v1/recognitions/" + TASK_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void malformedRecognitionIdReturns400() throws Exception {
        when(service.get("local-user", "not-a-uuid"))
                .thenThrow(RecognitionApiException.validationFailed("recognitionId 格式非法"));

        mockMvc.perform(get("/api/v1/recognitions/not-a-uuid")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void confirmRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/v1/recognitions/" + TASK_ID + "/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"candidateId\":\"" + CANDIDATE_ID + "\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void confirmReturns200WithResult() throws Exception {
        when(confirmService.confirm(eq("local-user"), eq(TASK_ID), any()))
                .thenReturn(new RecognitionConfirmResult(TASK_ID, CANDIDATE_ID, RECORDING_ID, true, NOW));

        mockMvc.perform(post("/api/v1/recognitions/" + TASK_ID + "/confirm")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"candidateId\":\"" + CANDIDATE_ID + "\",\"addToLibrary\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recognitionId").value(TASK_ID))
                .andExpect(jsonPath("$.candidateId").value(CANDIDATE_ID))
                .andExpect(jsonPath("$.recordingId").value(RECORDING_ID))
                .andExpect(jsonPath("$.addedToLibrary").value(true))
                .andExpect(jsonPath("$.confirmedAt").exists());
    }

    @Test
    void confirmCrossUserReturns404() throws Exception {
        when(confirmService.confirm(eq("local-user"), eq(TASK_ID), any()))
                .thenThrow(new ResourceNotFoundException("识别任务不存在"));

        mockMvc.perform(post("/api/v1/recognitions/" + TASK_ID + "/confirm")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"candidateId\":\"" + CANDIDATE_ID + "\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void confirmNonSucceededReturns409() throws Exception {
        when(confirmService.confirm(eq("local-user"), eq(TASK_ID), any()))
                .thenThrow(RecognitionApiException.conflict("任务不是 SUCCEEDED，无法确认候选"));

        mockMvc.perform(post("/api/v1/recognitions/" + TASK_ID + "/confirm")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"candidateId\":\"" + CANDIDATE_ID + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));
    }

    @Test
    void confirmMockProviderTaskReturns403AndWritesNothing() throws Exception {
        // 真实 RecognitionConfirmService + 模拟仓储：证明经 HTTP 层同样被拒绝（不依赖桌面端）
        RecognitionRepository confirmRepository = mock(RecognitionRepository.class);
        CatalogRepository catalogRepository = mock(CatalogRepository.class);
        MusicEventWriter eventWriter = mock(MusicEventWriter.class);
        RecognitionHistoryService historyService = mock(RecognitionHistoryService.class);
        when(confirmRepository.findByIdAndUserId(TASK_ID, "local-user"))
                .thenReturn(Optional.of(mockSucceededTask()));
        RecognitionConfirmService realConfirmService = new RecognitionConfirmService(
                confirmRepository, catalogRepository, eventWriter, historyService,
                Clock.fixed(NOW, ZoneOffset.UTC));
        MockMvc mvc = buildMockMvc(realConfirmService);

        mvc.perform(post("/api/v1/recognitions/" + TASK_ID + "/confirm")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"candidateId\":\"" + CANDIDATE_ID + "\",\"addToLibrary\":true}"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.code").value("MOCK_RESULT_NOT_CONFIRMABLE"));

        verify(confirmRepository, never()).findCandidateForUpdate(any(), any());
        verifyNoInteractions(catalogRepository, eventWriter);
    }

    @Test
    void confirmMalformedCandidateIdReturns400() throws Exception {
        when(confirmService.confirm(eq("local-user"), eq(TASK_ID), any()))
                .thenThrow(RecognitionApiException.validationFailed("candidateId 格式非法"));

        mockMvc.perform(post("/api/v1/recognitions/" + TASK_ID + "/confirm")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"candidateId\":\"bad\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    /** Mock Provider 的 SUCCEEDED 任务，用于验证确认接口的拒绝路径 */
    private RecognitionTaskRecord mockSucceededTask() {
        return new RecognitionTaskRecord(TASK_ID, "local-user", RecognitionInputType.AUDIO_FINGERPRINT,
                null, null, "f".repeat(64), "dedupe", null, RecognitionTaskStatus.SUCCEEDED,
                "mock-recognition", 1, null, null, 1, 0, "trace", NOW, NOW, NOW, NOW.plusSeconds(86_400));
    }

    private RecognitionTaskRecord task(RecognitionTaskStatus status) {
        return new RecognitionTaskRecord(TASK_ID, "local-user", RecognitionInputType.RAW_AUDIO,
                CLIP_ID, CONSENT_ID, null, "dedupe", null, status, null, 0, null, null, 0, 0,
                "trace", NOW, null, null, NOW.plusSeconds(86_400));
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
