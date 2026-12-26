package com.musicbridge.webcontext;

import com.musicbridge.library.LibraryRecordingRow;
import com.musicbridge.library.LibraryRepository;
import com.musicbridge.web.InvalidRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 网页上下文服务：幂等、校验、关联曲库归属与不伪造歌曲元数据。
 */
class WebContextServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");
    private static final String USER = "local-user";
    private static final String OTHER = "other-user";
    private static final String CONTEXT_ID = "11111111-1111-4111-8111-111111111111";
    private static final String RECORDING_ID = "22222222-2222-4222-8222-222222222222";

    private InMemoryWebContextRepository repository;
    private LibraryRepository libraryRepository;
    private WebContextService service;

    @BeforeEach
    void setUp() {
        repository = new InMemoryWebContextRepository();
        libraryRepository = new FakeLibraryRepository();
        service = new WebContextService(repository, libraryRepository,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void createDerivesOriginAndDeduplicatesByClientContextId() {
        WebContextService.CreateCommand command = new WebContextService.CreateCommand(
                CONTEXT_ID, "示例视频", "https://www.example.com/watch?v=1#t=10",
                "视频标题", 12345, NOW.minusSeconds(30));
        WebContextService.CreateResult first = service.create(USER, command);
        assertFalse(first.deduplicated());
        assertEquals("https://www.example.com", first.record().pageOrigin());
        assertEquals(12345, first.record().playbackPositionMs());

        WebContextService.CreateResult second = service.create(USER, command);
        assertTrue(second.deduplicated());
        assertEquals(first.record().id(), second.record().id());
        assertEquals(1, repository.rows.size());
    }

    @Test
    void rejectsInvalidUrlAndCredentialsAndFutureTime() {
        assertThrows(InvalidRequestException.class, () -> service.create(USER, new WebContextService.CreateCommand(
                CONTEXT_ID, "标题", "file:///etc/passwd", null, null, null)));
        assertThrows(InvalidRequestException.class, () -> service.create(USER, new WebContextService.CreateCommand(
                CONTEXT_ID, "标题", "https://user:pass@example.com/watch", null, null, null)));
        assertThrows(InvalidRequestException.class, () -> service.create(USER, new WebContextService.CreateCommand(
                CONTEXT_ID, "标题", "https://example.com/a", null, -1, null)));
        assertThrows(InvalidRequestException.class, () -> service.create(USER, new WebContextService.CreateCommand(
                CONTEXT_ID, "标题", "https://example.com/a", null, null, NOW.plusSeconds(600))));
        assertThrows(InvalidRequestException.class, () -> service.create(USER, new WebContextService.CreateCommand(
                "not-uuid", "标题", "https://example.com/a", null, null, null)));
    }

    @Test
    void linkRecordingRequiresOwnLibraryAndDoesNotCreateSongEntity() {
        WebContextService.CreateResult created = service.create(USER, new WebContextService.CreateCommand(
                CONTEXT_ID, "页面标题", "https://example.com/watch", "videoTitle", 1000, NOW));
        String id = created.record().id();

        WebContextService.WebContextView linked = service.linkRecording(USER, id, RECORDING_ID);
        assertEquals(RECORDING_ID, linked.recordingId());
        assertEquals("晴天", linked.recordingTitle());
        assertFalse(linked.favorite());

        // 同一关联重复调用幂等
        assertEquals(RECORDING_ID, service.linkRecording(USER, id, RECORDING_ID).recordingId());
        assertEquals(1, repository.rows.size());

        // 非当前用户曲库歌曲拒绝
        assertThrows(com.musicbridge.security.ResourceNotFoundException.class,
                () -> service.linkRecording(OTHER, id, RECORDING_ID));
        // 页面标题不进入歌曲标题
        assertEquals("晴天", linked.recordingTitle());
        assertEquals("页面标题", linked.pageTitle());

        WebContextService.WebContextView unlinked = service.unlinkRecording(USER, id);
        assertNull(unlinked.recordingId());
        assertNull(unlinked.recordingTitle());
    }

    @Test
    void pageFiltersByRecordingAndUser() {
        service.create(USER, new WebContextService.CreateCommand(
                "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "页面一", "https://example.com/1",
                null, null, NOW.minusSeconds(10)));
        service.create(USER, new WebContextService.CreateCommand(
                "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "页面二", "https://example.com/2",
                null, null, NOW));
        service.create(OTHER, new WebContextService.CreateCommand(
                "cccccccc-cccc-4ccc-8ccc-cccccccccccc", "别人页面", "https://example.com/3",
                null, null, NOW));
        String firstId = repository.findByClientId(USER, "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
                .orElseThrow().id();
        service.linkRecording(USER, firstId, RECORDING_ID);

        assertEquals(2, service.page(USER, 0, 20, null).totalElements());
        WebContextService.WebContextPage filtered = service.page(USER, 0, 20, RECORDING_ID);
        assertEquals(1, filtered.totalElements());
        assertEquals("页面一", filtered.items().get(0).pageTitle());
        assertEquals(1, service.page(OTHER, 0, 20, null).totalElements());
    }

    private static final class InMemoryWebContextRepository implements WebContextRepository {
        private final List<WebContextRecord> rows = new ArrayList<>();

        @Override
        public void insert(WebContextRecord record) {
            if (rows.stream().anyMatch(row -> row.userId().equals(record.userId())
                    && row.clientContextId().equals(record.clientContextId()))) {
                throw new org.springframework.dao.DuplicateKeyException("dup");
            }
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
            if (!USER.equals(userId)) {
                return Optional.empty();
            }
            return Optional.ofNullable(rows.get(recordingId));
        }

        @Override
        public long count(String userId) {
            return USER.equals(userId) ? rows.size() : 0;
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
            if (!USER.equals(userId) || row == null) {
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
            return USER.equals(userId) && rows.remove(recordingId) != null;
        }

        @Override
        public Map<String, Map<String, String>> findExternalIds(Collection<String> recordingIds) {
            return Map.of();
        }
    }
}
