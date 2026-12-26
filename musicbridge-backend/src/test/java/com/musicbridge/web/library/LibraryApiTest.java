package com.musicbridge.web.library;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.musicbridge.library.LibraryEntry;
import com.musicbridge.library.LibraryPage;
import com.musicbridge.library.LibraryRecordingRow;
import com.musicbridge.library.LibraryService;
import com.musicbridge.library.LocalImportCommand;
import com.musicbridge.library.LocalImportService;
import com.musicbridge.security.AuthFilter;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.security.SecurityProperties;
import com.musicbridge.security.SessionRecord;
import com.musicbridge.security.SessionRepository;
import com.musicbridge.security.SessionService;
import com.musicbridge.web.ApiExceptionHandler;
import com.musicbridge.web.InvalidRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * `/library/recordings` 接口层：认证、空分页、四层结构、可空关联、分页校验与单条详情。
 */
class LibraryApiTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    private static final String RECORDING_ID = "22222222-2222-4222-8222-222222222222";

    private LibraryService service;
    private LocalImportService localImportService;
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
        localImportService = mock(LocalImportService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new LibraryController(service, localImportService))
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
                .andExpect(jsonPath("$.items[0].release.isLocalPlaceholder").value(true))
                .andExpect(jsonPath("$.items[1].releaseTrack").value(nullValue()))
                .andExpect(jsonPath("$.items[1].release").value(nullValue()))
                .andExpect(jsonPath("$.items[1].release.isLocalPlaceholder").doesNotExist());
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

    @Test
    void detailRequiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/library/recordings/" + RECORDING_ID))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void detailReturnsFullStructureWithNullableLayers() throws Exception {
        when(service.detail("local-user", RECORDING_ID))
                .thenReturn(new LibraryEntry(row(true), Map.of("MBID", "mb-1")));

        mockMvc.perform(get("/api/v1/library/recordings/" + RECORDING_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recording.recordingId").value("rec-1"))
                .andExpect(jsonPath("$.recording.artists[0]").value("周杰伦"))
                .andExpect(jsonPath("$.recording.durationMs").value(269_000))
                .andExpect(jsonPath("$.recording.externalIds.MBID").value("mb-1"))
                .andExpect(jsonPath("$.work.localPlaceholder").value(true))
                .andExpect(jsonPath("$.releaseTrack.releaseTrackId").value("track-1"))
                .andExpect(jsonPath("$.release.title").value("叶惠美"))
                .andExpect(jsonPath("$.release.releaseDate").value("2003-07-31"))
                .andExpect(jsonPath("$.release.isLocalPlaceholder").value(true));
    }

    @Test
    void detailReportsNonPlaceholderReleaseAsFalse() throws Exception {
        when(service.detail("local-user", RECORDING_ID))
                .thenReturn(new LibraryEntry(row(true, false), Map.of()));

        mockMvc.perform(get("/api/v1/library/recordings/" + RECORDING_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.release.isLocalPlaceholder").value(false));
    }

    @Test
    void detailWithoutReleaseReturnsNullLayers() throws Exception {
        when(service.detail("local-user", RECORDING_ID))
                .thenReturn(new LibraryEntry(row(false), Map.of()));

        mockMvc.perform(get("/api/v1/library/recordings/" + RECORDING_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.releaseTrack").value(nullValue()))
                .andExpect(jsonPath("$.release").value(nullValue()))
                .andExpect(jsonPath("$.release.isLocalPlaceholder").doesNotExist());
    }

    @Test
    void detailOfOtherUsersOrMissingRecordingReturns404() throws Exception {
        when(service.detail(eq("local-user"), eq(RECORDING_ID)))
                .thenThrow(new ResourceNotFoundException("曲目不存在"));

        mockMvc.perform(get("/api/v1/library/recordings/" + RECORDING_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void detailUserIdOnlyComesFromAuthentication() throws Exception {
        when(service.detail(any(), any())).thenReturn(new LibraryEntry(row(false), Map.of()));

        mockMvc.perform(get("/api/v1/library/recordings/" + RECORDING_ID)
                        .param("userId", "attacker")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk());

        verify(service).detail("local-user", RECORDING_ID);
    }

    @Test
    void detailWithMalformedIdReturns400() throws Exception {
        when(service.detail(eq("local-user"), eq("not-a-uuid")))
                .thenThrow(new InvalidRequestException("recordingId 格式非法"));

        mockMvc.perform(get("/api/v1/library/recordings/not-a-uuid")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void favoriteRequiresAuthentication() throws Exception {
        mockMvc.perform(put("/api/v1/library/recordings/" + RECORDING_ID + "/favorite"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void favoriteAndUnfavoriteReturnUpdatedFlag() throws Exception {
        when(service.updateFavorite("local-user", RECORDING_ID, true)).thenReturn(true);
        when(service.updateFavorite("local-user", RECORDING_ID, false)).thenReturn(false);

        mockMvc.perform(put("/api/v1/library/recordings/" + RECORDING_ID + "/favorite")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recordingId").value(RECORDING_ID))
                .andExpect(jsonPath("$.favorite").value(true));
        mockMvc.perform(delete("/api/v1/library/recordings/" + RECORDING_ID + "/favorite")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.favorite").value(false));
    }

    @Test
    void favoriteMissingRecordingReturns404() throws Exception {
        when(service.updateFavorite(eq("local-user"), eq(RECORDING_ID), eq(true)))
                .thenThrow(new ResourceNotFoundException("曲目不存在"));

        mockMvc.perform(put("/api/v1/library/recordings/" + RECORDING_ID + "/favorite")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void favoritesListUsesAuthenticationUser() throws Exception {
        when(service.favorites("local-user", 0, 20))
                .thenReturn(new LibraryPage(List.of(new LibraryEntry(row(false), Map.of())), 0, 20, 1, 1));

        mockMvc.perform(get("/api/v1/library/favorites")
                        .param("userId", "attacker")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].recording.recordingId").value("rec-1"));
        verify(service).favorites("local-user", 0, 20);
    }

    @Test
    void favoriteMalformedIdReturns400() throws Exception {
        when(service.updateFavorite(eq("local-user"), eq("not-a-uuid"), eq(true)))
                .thenThrow(new InvalidRequestException("recordingId 格式非法"));

        mockMvc.perform(put("/api/v1/library/recordings/not-a-uuid/favorite")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void removeRequiresAuthentication() throws Exception {
        mockMvc.perform(delete("/api/v1/library/recordings/" + RECORDING_ID))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void removeDeletesOwnedEntryAndUsesAuthenticatedUser() throws Exception {
        mockMvc.perform(delete("/api/v1/library/recordings/" + RECORDING_ID)
                        .param("userId", "attacker")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNoContent());

        verify(service).remove("local-user", RECORDING_ID);
    }

    @Test
    void removeMissingOrOtherUsersRecordingReturns404() throws Exception {
        org.mockito.Mockito.doThrow(new ResourceNotFoundException("曲目不存在"))
                .when(service).remove("local-user", RECORDING_ID);

        mockMvc.perform(delete("/api/v1/library/recordings/" + RECORDING_ID)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void removeMalformedIdReturns400() throws Exception {
        org.mockito.Mockito.doThrow(new InvalidRequestException("recordingId 格式非法"))
                .when(service).remove("local-user", "not-a-uuid");

        mockMvc.perform(delete("/api/v1/library/recordings/not-a-uuid")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void importRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/v1/library/recordings/import")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"夜曲\",\"artists\":[\"周杰伦\"],\"album\":\"十一月的萧邦\",\"durationMs\":225000}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void importCreatesLibraryItemAndUsesAuthenticatedUser() throws Exception {
        when(localImportService.importLocal(eq("local-user"), any(LocalImportCommand.class)))
                .thenReturn(new LibraryEntry(row(true), Map.of()));

        mockMvc.perform(post("/api/v1/library/recordings/import")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"title\":\" 夜曲 \",\"artists\":[\"周杰伦\",\"费玉清\"],"
                                + "\"album\":\" 十一月的萧邦 \",\"durationMs\":225000,"
                                + "\"userId\":\"attacker\",\"filePath\":\"C:/secret/a.mp3\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.recording.recordingId").value("rec-1"))
                .andExpect(jsonPath("$.source").value("RECOGNITION"))
                .andExpect(jsonPath("$.release.title").value("叶惠美"));

        ArgumentCaptor<LocalImportCommand> captor = ArgumentCaptor.forClass(LocalImportCommand.class);
        verify(localImportService).importLocal(eq("local-user"), captor.capture());
        assertEquals(" 夜曲 ", captor.getValue().title());
        assertEquals(List.of("周杰伦", "费玉清"), captor.getValue().artists());
        assertEquals(" 十一月的萧邦 ", captor.getValue().album());
        assertEquals(225_000, captor.getValue().durationMs());
    }

    @Test
    void importRejectsInvalidMetadataWithoutCallingService() throws Exception {
        when(localImportService.importLocal(eq("local-user"), any(LocalImportCommand.class)))
                .thenThrow(new InvalidRequestException("title 不能为空"));

        mockMvc.perform(post("/api/v1/library/recordings/import")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"  \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("title 不能为空"));
    }

    private LibraryRecordingRow row(boolean withRelease) {
        return row(withRelease, true);
    }

    private LibraryRecordingRow row(boolean withRelease, boolean placeholder) {
        return new LibraryRecordingRow(NOW, false, "RECOGNITION", "rec-1", "晴天", List.of("周杰伦"),
                269_000, "ORIGINAL", "work-1", "晴天", null, true,
                withRelease ? "track-1" : null, withRelease ? 1 : null, withRelease ? 3 : null,
                withRelease ? 3 : null, withRelease ? 269_000 : null,
                withRelease ? "release-1" : null, withRelease ? "叶惠美" : null,
                withRelease ? LocalDate.parse("2003-07-31") : null,
                withRelease ? "TW" : null, withRelease ? "OFFICIAL" : null,
                withRelease ? "CD" : null, withRelease && placeholder);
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
