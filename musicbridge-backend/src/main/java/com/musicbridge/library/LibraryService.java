package com.musicbridge.library;

import com.musicbridge.web.InvalidRequestException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 曲库读取：只返回认证用户自己的 user_library，按入库时间倒序分页。
 */
@Service
public class LibraryService {

    static final int DEFAULT_SIZE = 20;
    static final int MAX_SIZE = 100;
    private static final long MAX_OFFSET = 10_000_000L;

    private final LibraryRepository repository;

    public LibraryService(LibraryRepository repository) {
        this.repository = repository;
    }

    public LibraryPage page(String userId, Integer page, Integer size) {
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

        long total = repository.count(userId);
        List<LibraryRecordingRow> rows = total == 0
                ? List.of()
                : repository.findPage(userId, (int) offset, resolvedSize);
        Map<String, Map<String, String>> externalIds = repository.findExternalIds(
                rows.stream().map(LibraryRecordingRow::recordingId).toList());
        List<LibraryEntry> items = rows.stream()
                .map(row -> new LibraryEntry(row,
                        externalIds.getOrDefault(row.recordingId(), Map.of())))
                .toList();
        int totalPages = total == 0 ? 0 : (int) ((total + resolvedSize - 1) / resolvedSize);
        return new LibraryPage(items, resolvedPage, resolvedSize, total, totalPages);
    }
}
