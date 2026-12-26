package com.musicbridge.webcontext;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.library.LibraryRecordingRow;
import com.musicbridge.library.LibraryRepository;
import com.musicbridge.library.LibraryService;
import com.musicbridge.security.AuthFilter;
import com.musicbridge.security.ExtensionPairingController;
import com.musicbridge.security.ExtensionPairingService;
import com.musicbridge.security.SecurityProperties;
import com.musicbridge.security.SessionRecord;
import com.musicbridge.security.SessionRepository;
import com.musicbridge.security.SessionService;
import com.musicbridge.settings.SettingsRepository;
import com.musicbridge.web.ApiExceptionHandler;
import com.musicbridge.web.InvalidRequestException;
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
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * M8 扩展接口安全边界与配对令牌测试：最小权限、Origin 校验、幂等提交、快捷收藏与跨用户隔离。
 */
class ExtensionApiTest {

    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");
    private static final String RECORDING_ID = "22222222-2222-4222-8222-222222222222";
    private static final String EXTENSION_ORIGIN = "chrome-extension://abcdefghijklmnopabcdefghijklmnop";
    private static final String CLIENT_CONTEXT_ID = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";

    private MockMvc mockMvc;
    private String sessionToken;
    private String extensionToken;
    private InMemorySettingsRepository settingsRepository;
    private InMemoryWebContextRepository contextRepository;
    private SecurityProperties properties;
    private ExtensionPairingService pairingService;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        properties = new SecurityProperties();
        properties.setLocalUserId("local-user");
        properties.setLocalUsername("local");
        properties.setLocalPassword("test-password");
        properties.getCors().setAllowedOrigins(List.of("http://localhost:5173"));
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        SessionService sessionService = new SessionService(new InMemorySessionRepository(), properties, clock);
        sessionToken = sessionService.login("local", "test-password").token();
        settingsRepository = new InMemorySettingsRepository();
        pairingService = new ExtensionPairingService(settingsRepository, properties, objectMapper);
        extensionToken = pairingService.getOrCreateToken();
        contextRepository = new InMemoryWebContextRepository();
        LibraryRepository libraryRepository = new FakeLibraryRepository();
        WebContextService webContextService = new WebContextService(contextRepository, libraryRepository, clock);
        LibraryService libraryService = new LibraryService(libraryRepository);

        mockMvc = MockMvcBuilders.standaloneSetup(
                        new ExtensionApiController(webContextService, libraryService, pairingService),
                        new WebContextController(webContextService),
                        new ExtensionPairingController(pairingService))
                .setControllerAdvice(new ApiExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper),
                        new StringHttpMessageConverter(StandardCharsets.UTF_8))
                .addFilters(new com.musicbridge.security.CorsConfig().corsFilter(properties),
                        new AuthFilter(sessionService, pairingService, objectMapper))
                .build();
    }

    @Test
    void extensionRequiresPairingTokenAndRejectsWebOrigin() throws Exception {
        mockMvc.perform(get("/api/v1/extension/status"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("EXTENSION_UNAUTHORIZED"));
        mockMvc.perform(get("/api/v1/extension/status")
                        .header("X-MusicBridge-Extension-Token", "wrong-token"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/extension/status")
                        .header("X-MusicBridge-Extension-Token", extensionToken)
                        .header(HttpHeaders.ORIGIN, "https://evil.example"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(get("/api/v1/extension/status")
                        .header("X-MusicBridge-Extension-Token", extensionToken)
                        .header(HttpHeaders.ORIGIN, EXTENSION_ORIGIN))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, EXTENSION_ORIGIN))
                .andExpect(jsonPath("$.connected").value(true))
                .andExpect(jsonPath("$.userId").value("local-user"))
                .andExpect(jsonPath("$.contextCount").value(0));
    }

    @Test
    void submitContextValidatesAndDeduplicates() throws Exception {
        String body = "{\"clientContextId\":\"" + CLIENT_CONTEXT_ID + "\",\"pageTitle\":\"视频页\","
                + "\"pageUrl\":\"https://example.com/watch?v=1\",\"videoTitle\":\"视频标题\","
                + "\"playbackPositionMs\":4200,\"capturedAt\":\"2026-12-24T11:59:30Z\"}";
        mockMvc.perform(post("/api/v1/extension/contexts")
                        .header("X-MusicBridge-Extension-Token", extensionToken)
                        .header(HttpHeaders.ORIGIN, EXTENSION_ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.deduplicated").value(false))
                .andExpect(jsonPath("$.context.pageOrigin").value("https://example.com"))
                .andExpect(jsonPath("$.context.recordingId").value(nullValue()));
        mockMvc.perform(post("/api/v1/extension/contexts")
                        .header("X-MusicBridge-Extension-Token", extensionToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deduplicated").value(true));
        // 非法 URL / 凭据被拒绝
        mockMvc.perform(post("/api/v1/extension/contexts")
                        .header("X-MusicBridge-Extension-Token", extensionToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clientContextId\":\"bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb\","
                                + "\"pageTitle\":\"x\",\"pageUrl\":\"javascript:alert(1)\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/extension/contexts")
                        .header("X-MusicBridge-Extension-Token", extensionToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clientContextId\":\"cccccccc-cccc-4ccc-8ccc-cccccccccccc\","
                                + "\"pageTitle\":\"x\",\"pageUrl\":\"https://u:p@example.com/a\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void linkFavoriteAndUnfavoriteFlow() throws Exception {
        String body = "{\"clientContextId\":\"" + CLIENT_CONTEXT_ID + "\",\"pageTitle\":\"视频页\","
                + "\"pageUrl\":\"https://example.com/watch?v=1\"}";
        mockMvc.perform(post("/api/v1/extension/contexts")
                        .header("X-MusicBridge-Extension-Token", extensionToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated());
        String contextId = contextRepository.rows.get(0).id();

        // 桌面端会话关联上下文到曲库歌曲
        mockMvc.perform(post("/api/v1/web-contexts/{id}/link", contextId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + sessionToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"recordingId\":\"" + RECORDING_ID + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recordingId").value(RECORDING_ID))
                .andExpect(jsonPath("$.recordingTitle").value("晴天"))
                .andExpect(jsonPath("$.favorite").value(false));

        // 扩展看到关联内容并快捷收藏
        mockMvc.perform(get("/api/v1/extension/contexts")
                        .header("X-MusicBridge-Extension-Token", extensionToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].recordingTitle").value("晴天"));
        mockMvc.perform(put("/api/v1/extension/contexts/{id}/favorite", contextId)
                        .header("X-MusicBridge-Extension-Token", extensionToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.favorite").value(true));
        mockMvc.perform(delete("/api/v1/extension/contexts/{id}/favorite", contextId)
                        .header("X-MusicBridge-Extension-Token", extensionToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.favorite").value(false));

        // 曲库按 recordingId 过滤可查看关联网页
        mockMvc.perform(get("/api/v1/web-contexts")
                        .param("recordingId", RECORDING_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + sessionToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(contextId));

        // 解除关联不会删除上下文
        mockMvc.perform(delete("/api/v1/web-contexts/{id}/link", contextId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + sessionToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recordingId").value(nullValue()));
        mockMvc.perform(get("/api/v1/extension/contexts/{id}", contextId)
                        .header("X-MusicBridge-Extension-Token", extensionToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pageTitle").value("视频页"));
    }

    @Test
    void favoriteRequiresLinkedRecording() throws Exception {
        mockMvc.perform(post("/api/v1/extension/contexts")
                        .header("X-MusicBridge-Extension-Token", extensionToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clientContextId\":\"" + CLIENT_CONTEXT_ID + "\","
                                + "\"pageTitle\":\"视频页\",\"pageUrl\":\"https://example.com/a\"}"))
                .andExpect(status().isCreated());
        String contextId = contextRepository.rows.get(0).id();
        mockMvc.perform(put("/api/v1/extension/contexts/{id}/favorite", contextId)
                        .header("X-MusicBridge-Extension-Token", extensionToken))
                .andExpect(status().isBadRequest());
    }

    @Test
    void pairingEndpointRequiresDesktopSessionAndRegenerateInvalidatesOldToken() throws Exception {
        mockMvc.perform(get("/api/v1/extension-pairing"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/extension-pairing")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + sessionToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").value(extensionToken))
                .andExpect(jsonPath("$.boundUserId").value("local-user"));
        mockMvc.perform(post("/api/v1/extension-pairing/regenerate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + sessionToken))
                .andExpect(status().isOk());
        assertNotEquals(extensionToken, pairingService.getOrCreateToken());
        mockMvc.perform(get("/api/v1/extension/status")
                        .header("X-MusicBridge-Extension-Token", extensionToken))
                .andExpect(status().isUnauthorized());
    }

    private static final class InMemorySettingsRepository implements SettingsRepository {
        private final Map<String, String> appSettings = new LinkedHashMap<>();

        @Override
        public Optional<com.musicbridge.settings.UserSettingRecord> findUserSetting(String userId) {
            return Optional.empty();
        }

        @Override
        public void upsertUserSetting(String userId, String lyricsLanguage, boolean lyricsPreferSynced,
                                      String translationProvider, String translationLanguage) {
        }

        @Override
        public Optional<String> findAppSetting(String key) {
            return Optional.ofNullable(appSettings.get(key));
        }

        @Override
        public void upsertAppSetting(String key, String valueJson) {
            appSettings.put(key, valueJson);
        }
    }

    private static final class InMemorySessionRepository implements SessionRepository {
        private final Map<String, SessionRecord> sessions = new HashMap<>();

        @Override
        public void save(SessionRecord session) {
            sessions.put(session.tokenHash(), session);
        }

        @Override
        public Optional<SessionRecord> findActive(String tokenHash, Instant now) {
            return Optional.ofNullable(sessions.get(tokenHash))
                    .filter(session -> session.revokedAt() == null && session.expiresAt().isAfter(now));
        }

        @Override
        public boolean revoke(String sessionId, Instant now) {
            return true;
        }
    }

    private static final class InMemoryWebContextRepository implements WebContextRepository {
        private final List<WebContextRecord> rows = new ArrayList<>();

        @Override
        public void insert(WebContextRecord record) {
            rows.add(record);
        }

        @Override
        public Optional<WebContextRecord> findByClientId(String userId, String clientContextId) {
            return rows.stream().filter(row -> row.userId().equals(userId)
                    && row.clientContextId().equals(clientContextId)).findFirst();
        }

        @Override
        public Optional<WebContextRecord> findByIdAndUserId(String id, String userId) {
            return rows.stream().filter(row -> row.id().equals(id) && row.userId().equals(userId)).findFirst();
        }

        @Override
        public long count(String userId, String recordingId) {
            return rows.stream().filter(row -> row.userId().equals(userId)
                    && (recordingId == null || recordingId.equals(row.recordingId()))).count();
        }

        @Override
        public List<WebContextRecord> findPage(String userId, String recordingId, int offset, int limit) {
            return rows.stream().filter(row -> row.userId().equals(userId)
                            && (recordingId == null || recordingId.equals(row.recordingId())))
                    .sorted(Comparator.comparing(WebContextRecord::capturedAt).reversed())
                    .skip(offset).limit(limit).toList();
        }

        @Override
        public boolean linkRecording(String userId, String id, String recordingId) {
            for (int i = 0; i < rows.size(); i++) {
                WebContextRecord row = rows.get(i);
                if (row.id().equals(id) && row.userId().equals(userId)) {
                    rows.set(i, new WebContextRecord(row.id(), row.userId(), row.clientContextId(),
                            row.pageTitle(), row.pageUrl(), row.pageOrigin(), row.videoTitle(),
                            row.playbackPositionMs(), row.capturedAt(), recordingId,
                            row.createdAt(), row.updatedAt()));
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean unlinkRecording(String userId, String id) {
            return linkRecording(userId, id, null);
        }
    }

    private static final class FakeLibraryRepository implements LibraryRepository {
        private final Map<String, LibraryRecordingRow> rows = new LinkedHashMap<>();

        FakeLibraryRepository() {
            rows.put(RECORDING_ID, new LibraryRecordingRow(NOW, false, "RECOGNITION",
                    RECORDING_ID, "晴天", List.of("周杰伦"), 269000, "ORIGINAL",
                    "work-1", "晴天", null, true,
                    null, null, null, null, null,
                    null, null, null, null, null, null, false));
        }

        @Override
        public List<LibraryRecordingRow> findPage(String userId, int offset, int limit) {
            return List.copyOf(rows.values());
        }

        @Override
        public Optional<LibraryRecordingRow> findDetail(String userId, String recordingId) {
            return "local-user".equals(userId) ? Optional.ofNullable(rows.get(recordingId)) : Optional.empty();
        }

        @Override
        public long count(String userId) {
            return "local-user".equals(userId) ? rows.size() : 0;
        }

        @Override
        public List<LibraryRecordingRow> findFavoritesPage(String userId, int offset, int limit) {
            return List.of();
        }

        @Override
        public long countFavorites(String userId) {
            return 0;
        }

        @Override
        public boolean updateFavorite(String userId, String recordingId, boolean favorite) {
            LibraryRecordingRow row = rows.get(recordingId);
            if (!"local-user".equals(userId) || row == null) {
                return false;
            }
            rows.put(recordingId, new LibraryRecordingRow(row.addedAt(), favorite, row.source(),
                    row.recordingId(), row.recordingTitle(), row.artists(), row.durationMs(),
                    row.versionType(), row.workId(), row.workTitle(), row.workLanguage(),
                    row.localPlaceholder(), row.releaseTrackId(), row.discNumber(), row.trackNumber(),
                    row.trackPosition(), row.trackDurationMs(), row.releaseId(), row.releaseTitle(),
                    row.releaseDate(), row.releaseCountry(), row.releaseStatus(), row.mediumFormat(),
                    row.releaseLocalPlaceholder()));
            return true;
        }

        @Override
        public boolean remove(String userId, String recordingId) {
            return "local-user".equals(userId) && rows.remove(recordingId) != null;
        }

        @Override
        public Map<String, Map<String, String>> findExternalIds(Collection<String> recordingIds) {
            return Map.of();
        }
    }
}
