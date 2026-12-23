package com.musicbridge.web.download;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.download.DownloadApiException;
import com.musicbridge.download.DownloadTaskRecord;
import com.musicbridge.download.DownloadTaskService;
import com.musicbridge.download.DownloadTaskStatus;
import com.musicbridge.download.RecordingSourceService;
import com.musicbridge.download.RecordingSourcesResult;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * M6 接口层：来源能力响应、下载任务创建/查询/取消与受控字节流。
 */
class DownloadApiTest {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");
    private static final String RECORDING_ID = "22222222-2222-4222-8222-222222222222";
    private static final String TASK_ID = "44444444-4444-4444-8444-444444444444";

    private RecordingSourceService sourceService;
    private DownloadTaskService taskService;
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
        sourceService = mock(RecordingSourceService.class);
        taskService = mock(DownloadTaskService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new RecordingSourceController(sourceService),
                        new DownloadTaskController(taskService))
                .setControllerAdvice(new ApiExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper),
                        new StringHttpMessageConverter(StandardCharsets.UTF_8))
                .addFilters(new AuthFilter(sessionService, objectMapper))
                .build();
    }

    @Test
    void requiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/recordings/" + RECORDING_ID + "/sources"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/downloads"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/downloads/" + TASK_ID + "/content"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void returnsSourcesWithCapabilityClassification() throws Exception {
        RecordingSourcesResult result = new RecordingSourcesResult(RECORDING_ID,
                List.of(new RecordingSourcesResult.PublicDownloadSource("src-1", "archiveorg", "Internet Archive",
                        "DOWNLOAD", "晴天", List.of("周杰伦"), "叶惠美", "song.flac", "FLAC", "audio/flac",
                        1234L, "FLAC 无损音频", "CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/",
                        "https://archive.org/details/item-1")),
                true, null, null, null,
                List.of(new RecordingSourcesResult.SourceCapabilityStatus("DOWNLOAD", true, null, null, null),
                        new RecordingSourcesResult.SourceCapabilityStatus("PREVIEW", false, "TERMS_UNVERIFIED", "未核实", null),
                        new RecordingSourcesResult.SourceCapabilityStatus("STORE_PAGE", false, "NO_STORE_PAGE", null, null),
                        new RecordingSourcesResult.SourceCapabilityStatus("LOCAL_FILE", true, null, "桌面端管理", null)));
        when(sourceService.sources("local-user", RECORDING_ID)).thenReturn(result);

        mockMvc.perform(get("/api/v1/recordings/" + RECORDING_ID + "/sources")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recordingId").value(RECORDING_ID))
                .andExpect(jsonPath("$.downloadAvailable").value(true))
                .andExpect(jsonPath("$.downloadUnavailableReason").value(nullValue()))
                .andExpect(jsonPath("$.downloadSources[0].sourceId").value("src-1"))
                .andExpect(jsonPath("$.downloadSources[0].capability").value("DOWNLOAD"))
                .andExpect(jsonPath("$.downloadSources[0].license").value("CC BY 4.0"))
                .andExpect(jsonPath("$.downloadSources[0].sourceUrl").doesNotExist())
                .andExpect(jsonPath("$.capabilities[0].capability").value("DOWNLOAD"))
                .andExpect(jsonPath("$.capabilities[1].reason").value("TERMS_UNVERIFIED"))
                .andExpect(jsonPath("$.capabilities[3].capability").value("LOCAL_FILE"));
    }

    @Test
    void createsListsGetsAndCancelsDownloadTask() throws Exception {
        DownloadTaskRecord task = task(DownloadTaskStatus.READY);
        when(taskService.create("local-user", RECORDING_ID, "src-1"))
                .thenReturn(new DownloadTaskService.CreateResult(task, true));
        when(taskService.page("local-user", 0, 20))
                .thenReturn(new DownloadTaskService.TaskPage(List.of(task), 0, 20, 1, 1));
        when(taskService.get("local-user", TASK_ID)).thenReturn(task);
        when(taskService.cancel("local-user", TASK_ID)).thenReturn(task(task.status() == DownloadTaskStatus.READY
                ? DownloadTaskStatus.CANCELLED : task.status()));
        when(taskService.cancel(eq("local-user"), eq(TASK_ID)))
                .thenReturn(task(DownloadTaskStatus.CANCELLED));

        mockMvc.perform(post("/api/v1/recordings/" + RECORDING_ID + "/downloads")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sourceId\":\"src-1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.taskId").value(TASK_ID))
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.deduplicated").value(true))
                .andExpect(jsonPath("$.sourceUrl").doesNotExist());

        mockMvc.perform(get("/api/v1/downloads")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].taskId").value(TASK_ID))
                .andExpect(jsonPath("$.totalElements").value(1));

        mockMvc.perform(get("/api/v1/downloads/" + TASK_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.license").value("CC BY 4.0"));

        mockMvc.perform(post("/api/v1/downloads/" + TASK_ID + "/cancel")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.error.code").value("DOWNLOAD_CANCELLED"))
                .andExpect(jsonPath("$.error.retryable").value(true));
    }

    @Test
    void mapsDownloadConflictTo409WithCode() throws Exception {
        when(taskService.create("local-user", RECORDING_ID, "expired"))
                .thenThrow(DownloadApiException.conflict("SOURCE_EXPIRED", "来源已过期"));

        mockMvc.perform(post("/api/v1/recordings/" + RECORDING_ID + "/downloads")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sourceId\":\"expired\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SOURCE_EXPIRED"));
    }

    @Test
    void streamsBytesFromServiceHandle() throws Exception {
        DownloadTaskService.StreamHandle handle = new DownloadTaskService.StreamHandle(
                TASK_ID, "local-user", new Stream("ID3abc".getBytes(StandardCharsets.ISO_8859_1)),
                6L, 6L, "song.mp3", "MP3", "audio/mpeg");
        when(taskService.beginStream("local-user", TASK_ID)).thenReturn(handle);
        doAnswer(invocation -> {
            DownloadTaskService.StreamHandle current = invocation.getArgument(0);
            java.io.OutputStream out = invocation.getArgument(1);
            out.write(current.stream().input().readAllBytes());
            current.stream().close();
            return null;
        }).when(taskService).transfer(any(), any());

        MvcResult started = mockMvc.perform(get("/api/v1/downloads/" + TASK_ID + "/content")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(request().asyncStarted())
                .andReturn();
        MvcResult completed = mockMvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andExpect(header().string("X-MusicBridge-Download-Task", TASK_ID))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();
        assertEquals("ID3abc", completed.getResponse().getContentAsString(StandardCharsets.ISO_8859_1));
    }

    private static DownloadTaskRecord task(DownloadTaskStatus status) {
        return new DownloadTaskRecord(TASK_ID, "local-user", RECORDING_ID, "archiveorg", "src-1",
                "item-1/song.mp3", "song.mp3", "MP3", "audio/mpeg", 1234L, 0L, 1234L,
                "CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/",
                "https://archive.org/details/item-1", status, null, null, NOW, null, null);
    }

    private static final class Stream implements com.musicbridge.download.RemoteDownloadStream {
        private final java.io.ByteArrayInputStream input;
        private final long size;

        private Stream(byte[] bytes) {
            this.input = new java.io.ByteArrayInputStream(bytes);
            this.size = bytes.length;
        }

        @Override
        public InputStream input() {
            return input;
        }

        @Override
        public long contentLength() {
            return size;
        }

        @Override
        public String contentType() {
            return "audio/mpeg";
        }

        @Override
        public String finalUrl() {
            return "https://archive.org/download/item-1/song.mp3";
        }

        @Override
        public void close() {
            try {
                input.close();
            } catch (java.io.IOException ignored) {
                // ignore
            }
        }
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
