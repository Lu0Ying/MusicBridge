package com.musicbridge.web.playlist;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.library.LibraryEntry;
import com.musicbridge.library.LibraryRecordingRow;
import com.musicbridge.playlist.PlaylistItemSong;
import com.musicbridge.playlist.PlaylistItemsPage;
import com.musicbridge.playlist.PlaylistRecord;
import com.musicbridge.playlist.PlaylistService;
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
 * 歌单接口：认证、创建/重命名/删除、歌曲增删查与状态码。
 */
class PlaylistApiTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");
    private static final String PLAYLIST_ID = "22222222-2222-4222-8222-222222222222";
    private static final String RECORDING_ID = "11111111-1111-4111-8111-111111111111";

    private PlaylistService service;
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
        service = mock(PlaylistService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new PlaylistController(service))
                .setControllerAdvice(new ApiExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper),
                        new StringHttpMessageConverter(StandardCharsets.UTF_8))
                .addFilters(new AuthFilter(sessionService, objectMapper))
                .build();
    }

    @Test
    void requiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/playlists")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/playlists").contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"x\"}")).andExpect(status().isUnauthorized());
    }

    @Test
    void createRenameDeleteAndListPlaylists() throws Exception {
        PlaylistRecord playlist = new PlaylistRecord(PLAYLIST_ID, "local-user", "通勤", NOW, NOW, 0);
        when(service.list("local-user")).thenReturn(List.of(playlist));
        when(service.create("local-user", "通勤")).thenReturn(playlist);
        when(service.rename("local-user", PLAYLIST_ID, "新名"))
                .thenReturn(new PlaylistRecord(PLAYLIST_ID, "local-user", "新名", NOW, NOW, 0));

        mockMvc.perform(get("/api/v1/playlists")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].playlistId").value(PLAYLIST_ID));
        mockMvc.perform(post("/api/v1/playlists")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"通勤\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.title").value("通勤"));
        mockMvc.perform(patch("/api/v1/playlists/" + PLAYLIST_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"新名\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("新名"));
        mockMvc.perform(delete("/api/v1/playlists/" + PLAYLIST_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNoContent());
    }

    @Test
    void addListAndRemoveItems() throws Exception {
        when(service.addItem("local-user", PLAYLIST_ID, RECORDING_ID))
                .thenReturn(new PlaylistService.AddItemResult("item-1", RECORDING_ID, true));
        PlaylistRecord playlist = new PlaylistRecord(PLAYLIST_ID, "local-user", "通勤", NOW, NOW, 1);
        LibraryEntry entry = new LibraryEntry(libraryRow(), Map.of());
        when(service.items("local-user", PLAYLIST_ID, 0, 50))
                .thenReturn(new PlaylistItemsPage(playlist,
                        List.of(new PlaylistItemSong("item-1", NOW, "001", entry)), 0, 50, 1, 1));

        mockMvc.perform(post("/api/v1/playlists/" + PLAYLIST_ID + "/items")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"recordingId\":\"" + RECORDING_ID + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.added").value(true));
        mockMvc.perform(get("/api/v1/playlists/" + PLAYLIST_ID + "/items")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].recording.recordingId").value(RECORDING_ID));
        mockMvc.perform(delete("/api/v1/playlists/" + PLAYLIST_ID + "/items/" + RECORDING_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNoContent());
    }

    @Test
    void malformedIdsReturn400() throws Exception {
        when(service.rename(eq("local-user"), eq("bad"), any()))
                .thenThrow(new InvalidRequestException("playlistId 格式非法"));

        mockMvc.perform(patch("/api/v1/playlists/bad")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    private LibraryRecordingRow libraryRow() {
        return new LibraryRecordingRow(NOW, false, "RECOGNITION", RECORDING_ID, "晴天",
                List.of("周杰伦"), 269_000, "ORIGINAL", "work-1", "晴天", null, true,
                null, null, null, null, null, null, null, null, null, null, null, false);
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
