package com.musicbridge.library;

import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.web.InvalidRequestException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 曲库读取：只返回认证用户自己的 user_library，按入库时间倒序分页。
 */
@Service
public class LibraryService {

    static final int DEFAULT_SIZE = 20;
    static final int MAX_SIZE = 100;
    private static final long MAX_OFFSET = 10_000_000L;
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final LibraryRepository repository;

    public LibraryService(LibraryRepository repository) {
        this.repository = repository;
    }

    public LibraryPage page(String userId, Integer page, Integer size) {
        return page(userId, page, size, false);
    }

    /** 收藏列表：与曲库分页使用同一响应结构，只保留 favorite=true 的当前用户条目 */
    public LibraryPage favorites(String userId, Integer page, Integer size) {
        return page(userId, page, size, true);
    }

    public boolean updateFavorite(String userId, String recordingId, boolean favorite) {
        if (recordingId == null || !UUID_PATTERN.matcher(recordingId).matches()) {
            throw new InvalidRequestException("recordingId 格式非法");
        }
        if (!repository.updateFavorite(userId, recordingId, favorite)) {
            throw new ResourceNotFoundException("曲目不存在");
        }
        return favorite;
    }

    /**
     * 将歌曲移出当前用户曲库：只删除 user_library 归属关系及当前用户歌单/网页上下文关联，
     * 不删除曲库目录记录，也不触碰用户本机音频文件；歌曲不存在或不属于当前用户时返回 404。
     */
    @org.springframework.transaction.annotation.Transactional
    public void remove(String userId, String recordingId) {
        if (recordingId == null || !UUID_PATTERN.matcher(recordingId).matches()) {
            throw new InvalidRequestException("recordingId 格式非法");
        }
        if (!repository.remove(userId, recordingId)) {
            throw new ResourceNotFoundException("曲目不存在");
        }
    }

    private LibraryPage page(String userId, Integer page, Integer size, boolean onlyFavorites) {
        int resolvedPage = page == null ? 0 : page;
        int resolvedSize = size == null ? DEFAULT_SIZE : size;
        if (resolvedPage < 0) {
            throw new InvalidRequestException("page 不能为负数");
        }
        if (resolvedSize < 1 || resolvedSize > MAX_SIZE) {
            throw new InvalidRequestException("size 必须在 1–100 之间");
        }
        long offset = (long) resolvedPage * resolvedSize;
        if (offset > MAX_OFFSET) {
            throw new InvalidRequestException("page 超出允许范围");
        }

        long total = onlyFavorites ? repository.countFavorites(userId) : repository.count(userId);
        List<LibraryRecordingRow> rows = total == 0
                ? List.of()
                : (onlyFavorites
                ? repository.findFavoritesPage(userId, (int) offset, resolvedSize)
                : repository.findPage(userId, (int) offset, resolvedSize));
        Map<String, Map<String, String>> externalIds = repository.findExternalIds(
                rows.stream().map(LibraryRecordingRow::recordingId).toList());
        List<LibraryEntry> items = rows.stream()
                .map(row -> new LibraryEntry(row,
                        externalIds.getOrDefault(row.recordingId(), Map.of())))
                .toList();
        int totalPages = total == 0 ? 0 : (int) ((total + resolvedSize - 1) / resolvedSize);
        return new LibraryPage(items, resolvedPage, resolvedSize, total, totalPages);
    }

    /**
     * 单条详情：只查认证用户自己的曲库。
     * <p>不存在、不属于该用户、Recording 已被删除统一 404，避免泄露资源是否存在；
     * Release/ReleaseTrack 按实际关联返回，缺失即 null，不补造。</p>
     */
    public LibraryEntry detail(String userId, String recordingId) {
        if (recordingId == null || !UUID_PATTERN.matcher(recordingId).matches()) {
            throw new InvalidRequestException("recordingId 格式非法");
        }
        LibraryRecordingRow row = repository.findDetail(userId, recordingId)
                .orElseThrow(() -> new ResourceNotFoundException("曲目不存在"));
        Map<String, Map<String, String>> externalIds = repository.findExternalIds(List.of(recordingId));
        return new LibraryEntry(row, externalIds.getOrDefault(recordingId, Map.of()));
    }
}
