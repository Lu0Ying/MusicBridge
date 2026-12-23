package com.musicbridge.playlist;

import com.musicbridge.library.LibraryEntry;
import com.musicbridge.library.LibraryRepository;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.web.InvalidRequestException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 简单歌单服务：创建/重命名/删除歌单与歌曲增删查。
 * <p>只允许当前用户操作自己的歌单，且只允许把当前用户曲库中的歌曲加入歌单。</p>
 */
@Service
public class PlaylistService {

    private static final int DEFAULT_SIZE = 50;
    private static final int MAX_SIZE = 100;
    private static final int MAX_TITLE_LENGTH = 255;
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final PlaylistRepository repository;
    private final LibraryRepository libraryRepository;
    private final Clock clock;

    public PlaylistService(PlaylistRepository repository, LibraryRepository libraryRepository, Clock clock) {
        this.repository = repository;
        this.libraryRepository = libraryRepository;
        this.clock = clock;
    }

    public List<PlaylistRecord> list(String userId) {
        return repository.listByUser(userId);
    }

    @Transactional
    public PlaylistRecord create(String userId, String rawTitle) {
        String title = validateTitle(rawTitle);
        Instant now = clock.instant();
        String id = UUID.randomUUID().toString();
        repository.insertPlaylist(id, userId, title, now);
        return new PlaylistRecord(id, userId, title, now, now, 0);
    }

    @Transactional
    public PlaylistRecord rename(String userId, String playlistId, String rawTitle) {
        String id = requireUuid(playlistId, "playlistId 格式非法");
        String title = validateTitle(rawTitle);
        Instant now = clock.instant();
        if (repository.updateTitle(userId, id, title, now) == 0) {
            throw new ResourceNotFoundException("歌单不存在");
        }
        return repository.findOwned(userId, id).orElseThrow(() -> new ResourceNotFoundException("歌单不存在"));
    }

    @Transactional
    public void delete(String userId, String playlistId) {
        String id = requireUuid(playlistId, "playlistId 格式非法");
        if (repository.deletePlaylist(userId, id) == 0) {
            throw new ResourceNotFoundException("歌单不存在");
        }
    }

    public PlaylistItemsPage items(String userId, String playlistId, Integer page, Integer size) {
        String id = requireUuid(playlistId, "playlistId 格式非法");
        int resolvedPage = page == null ? 0 : page;
        int resolvedSize = size == null ? DEFAULT_SIZE : size;
        if (resolvedPage < 0) {
            throw new InvalidRequestException("page 不能为负数");
        }
        if (resolvedSize < 1 || resolvedSize > MAX_SIZE) {
            throw new InvalidRequestException("size 必须在 1–100 之间");
        }
        PlaylistRecord playlist = repository.findOwned(userId, id)
                .orElseThrow(() -> new ResourceNotFoundException("歌单不存在"));
        long total = repository.countItems(id);
        int offset = resolvedPage * resolvedSize;
        List<PlaylistItemSongRow> rows = total == 0
                ? List.of()
                : repository.findItems(userId, id, offset, resolvedSize);
        Map<String, Map<String, String>> externalIds = libraryRepository.findExternalIds(
                rows.stream().map(row -> row.libraryRow().recordingId()).toList());
        List<PlaylistItemSong> items = rows.stream()
                .map(row -> new PlaylistItemSong(row.playlistItemId(), row.addedAt(), row.sortKey(),
                        new LibraryEntry(row.libraryRow(),
                                externalIds.getOrDefault(row.libraryRow().recordingId(), Map.of()))))
                .toList();
        int totalPages = total == 0 ? 0 : (int) ((total + resolvedSize - 1) / resolvedSize);
        return new PlaylistItemsPage(playlist, items, resolvedPage, resolvedSize, total, totalPages);
    }

    @Transactional
    public AddItemResult addItem(String userId, String playlistId, String recordingId) {
        String playlistUuid = requireUuid(playlistId, "playlistId 格式非法");
        String recordingUuid = requireUuid(recordingId, "recordingId 格式非法");
        if (repository.findOwned(userId, playlistUuid).isEmpty()) {
            throw new ResourceNotFoundException("歌单不存在");
        }
        if (!repository.isInUserLibrary(userId, recordingUuid)) {
            throw new ResourceNotFoundException("曲目不在当前用户曲库");
        }
        var existing = repository.findItem(playlistUuid, recordingUuid);
        if (existing.isPresent()) {
            return new AddItemResult(existing.get().id(), recordingUuid, false);
        }
        Instant now = clock.instant();
        String id = UUID.randomUUID().toString();
        String sortKey = String.format("%015d-%s", now.toEpochMilli(),
                UUID.randomUUID().toString().substring(0, 8));
        if (!repository.insertItem(id, playlistUuid, recordingUuid, sortKey, now)) {
            PlaylistItemRecord raced = repository.findItem(playlistUuid, recordingUuid)
                    .orElseThrow(() -> new IllegalStateException("歌单条目并发写入失败"));
            return new AddItemResult(raced.id(), recordingUuid, false);
        }
        repository.touchPlaylist(playlistUuid, now);
        return new AddItemResult(id, recordingUuid, true);
    }

    @Transactional
    public void removeItem(String userId, String playlistId, String recordingId) {
        String playlistUuid = requireUuid(playlistId, "playlistId 格式非法");
        String recordingUuid = requireUuid(recordingId, "recordingId 格式非法");
        if (repository.findOwned(userId, playlistUuid).isEmpty()) {
            throw new ResourceNotFoundException("歌单不存在");
        }
        repository.deleteItem(playlistUuid, recordingUuid);
        repository.touchPlaylist(playlistUuid, clock.instant());
    }

    private static String validateTitle(String rawTitle) {
        if (rawTitle == null) {
            throw new InvalidRequestException("歌单标题不能为空");
        }
        String title = rawTitle.trim();
        if (title.isEmpty()) {
            throw new InvalidRequestException("歌单标题不能为空");
        }
        if (title.length() > MAX_TITLE_LENGTH) {
            throw new InvalidRequestException("歌单标题不能超过 255 个字符");
        }
        return title;
    }

    private static String requireUuid(String raw, String message) {
        if (raw == null || !UUID_PATTERN.matcher(raw).matches()) {
            throw new InvalidRequestException(message);
        }
        return raw;
    }

    public record AddItemResult(String playlistItemId, String recordingId, boolean added) {
    }
}
