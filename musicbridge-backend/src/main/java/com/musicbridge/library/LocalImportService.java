package com.musicbridge.library;

import com.musicbridge.catalog.CatalogRecordingRecord;
import com.musicbridge.catalog.CatalogReleaseRecord;
import com.musicbridge.catalog.CatalogReleaseTrackRecord;
import com.musicbridge.catalog.CatalogRepository;
import com.musicbridge.catalog.CatalogWorkRecord;
import com.musicbridge.web.InvalidRequestException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 本地音乐导入曲库：把桌面端从本地音频文件读取到的元数据落为正式曲库记录。
 * <p>只创建本地占位 Work/Recording（专辑存在时创建本地占位 Release/ReleaseTrack）与
 * user_library 关联（source=LOCAL_IMPORT）；不接收本地路径，也不伪造外部标识或封面。</p>
 */
@Service
public class LocalImportService {

    static final String LOCAL_SOURCE = "LOCAL";
    static final String LIBRARY_SOURCE = "LOCAL_IMPORT";
    static final String DEFAULT_VERSION_TYPE = "ORIGINAL";
    static final int MAX_TITLE_LENGTH = 512;
    static final int MAX_ALBUM_LENGTH = 512;
    static final int MAX_ARTISTS = 20;
    static final int MAX_ARTIST_LENGTH = 200;
    static final int MAX_DURATION_MS = 24 * 60 * 60 * 1000;

    private final CatalogRepository catalogRepository;
    private final LibraryRepository libraryRepository;
    private final Clock clock;

    public LocalImportService(CatalogRepository catalogRepository,
                              LibraryRepository libraryRepository,
                              Clock clock) {
        this.catalogRepository = catalogRepository;
        this.libraryRepository = libraryRepository;
        this.clock = clock;
    }

    @Transactional
    public LibraryEntry importLocal(String userId, LocalImportCommand command) {
        if (userId == null || userId.isBlank()) {
            throw new InvalidRequestException("userId 不能为空");
        }
        if (command == null) {
            throw new InvalidRequestException("请求体不能为空");
        }
        String title = normalizeTitle(command.title());
        List<String> artists = normalizeArtists(command.artists());
        String album = normalizeAlbum(command.album());
        Integer durationMs = normalizeDuration(command.durationMs());
        Instant now = clock.instant();
        String linkKey = UUID.randomUUID().toString();
        String workId = UUID.randomUUID().toString();
        String recordingId = UUID.randomUUID().toString();

        catalogRepository.insertWork(new CatalogWorkRecord(
                workId, title, true, null, LOCAL_SOURCE, null, now));
        catalogRepository.insertRecording(new CatalogRecordingRecord(
                recordingId, workId, title, artists, durationMs, DEFAULT_VERSION_TYPE,
                LOCAL_SOURCE, linkKey, now));
        if (album != null) {
            String releaseId = UUID.randomUUID().toString();
            catalogRepository.insertRelease(new CatalogReleaseRecord(
                    releaseId, album, null, null, null, null, true,
                    LOCAL_SOURCE, linkKey, now));
            catalogRepository.insertReleaseTrack(new CatalogReleaseTrackRecord(
                    UUID.randomUUID().toString(), releaseId, recordingId,
                    1, 1, 0, durationMs));
        }
        catalogRepository.addToUserLibrary(userId, recordingId, now, LIBRARY_SOURCE);
        LibraryRecordingRow row = libraryRepository.findDetail(userId, recordingId)
                .orElseThrow(() -> new IllegalStateException("本地导入后未能读取曲库记录"));
        return new LibraryEntry(row, Map.of());
    }

    private static String normalizeTitle(String raw) {
        String title = trimToNull(raw);
        if (title == null) {
            throw new InvalidRequestException("title 不能为空");
        }
        if (title.length() > MAX_TITLE_LENGTH) {
            throw new InvalidRequestException("title 不能超过 " + MAX_TITLE_LENGTH + " 字符");
        }
        rejectControlChars(title, "title");
        return title;
    }

    private static List<String> normalizeArtists(List<String> rawArtists) {
        if (rawArtists == null || rawArtists.isEmpty()) {
            return List.of();
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String raw : rawArtists) {
            if (raw == null) {
                continue;
            }
            String artist = trimToNull(raw);
            if (artist == null) {
                continue;
            }
            rejectControlChars(artist, "artists");
            if (artist.length() > MAX_ARTIST_LENGTH) {
                throw new InvalidRequestException("单个艺人不能超过 " + MAX_ARTIST_LENGTH + " 字符");
            }
            unique.add(artist);
        }
        if (unique.size() > MAX_ARTISTS) {
            throw new InvalidRequestException("artists 不能超过 " + MAX_ARTISTS + " 个");
        }
        return List.copyOf(new ArrayList<>(unique));
    }

    private static String normalizeAlbum(String raw) {
        String album = trimToNull(raw);
        if (album == null) {
            return null;
        }
        if (album.length() > MAX_ALBUM_LENGTH) {
            throw new InvalidRequestException("album 不能超过 " + MAX_ALBUM_LENGTH + " 字符");
        }
        rejectControlChars(album, "album");
        return album;
    }

    private static Integer normalizeDuration(Integer durationMs) {
        if (durationMs == null) {
            return null;
        }
        if (durationMs < 0) {
            throw new InvalidRequestException("durationMs 不能为负数");
        }
        if (durationMs > MAX_DURATION_MS) {
            throw new InvalidRequestException("durationMs 超出允许范围");
        }
        return durationMs;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static void rejectControlChars(String value, String field) {
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            if (ch < 0x20 || ch == 0x7f) {
                throw new InvalidRequestException(field + " 包含非法控制字符");
            }
        }
    }
}
