package com.musicbridge.lyrics;

import com.musicbridge.provider.lyrics.LyricLineDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * 歌词持久化：复用既有 lyrics / lyric_line 表与 LyricsConsistencyService 的跨表一致性校验。
 * <p>原文 kind=ORIGINAL；翻译 kind=TRANSLATION；音译 kind=TRANSLITERATION。
 * 所有读取与写入都排除 mock-* Provider，避免示例结果被当作正式数据复用。</p>
 */
@Service
public class LyricsStore {

    private static final Logger log = LoggerFactory.getLogger(LyricsStore.class);
    private static final String KIND_ORIGINAL = "ORIGINAL";
    private static final String KIND_TRANSLATION = "TRANSLATION";
    private static final String KIND_TRANSLITERATION = "TRANSLITERATION";
    private static final Set<String> VARIANT_KINDS = Set.of(KIND_TRANSLATION, KIND_TRANSLITERATION);
    private static final String MOCK_PROVIDER_PREFIX = "mock";

    private final JdbcTemplate jdbcTemplate;
    private final LyricsConsistencyService consistencyService;

    public LyricsStore(JdbcTemplate jdbcTemplate, LyricsConsistencyService consistencyService) {
        this.jdbcTemplate = jdbcTemplate;
        this.consistencyService = consistencyService;
    }

    public Optional<StoredLyrics> find(String recordingId) {
        List<StoredHeader> headers = jdbcTemplate.query(
                "SELECT id, source_lyrics_id, language, provider_id, plain_text, updated_at FROM lyrics "
                        + "WHERE recording_id = ? AND kind = 'ORIGINAL' "
                        + "AND LOWER(provider_id) NOT LIKE ? "
                        + "ORDER BY updated_at DESC, id DESC LIMIT 1",
                (rs, rowNum) -> new StoredHeader(
                        rs.getString("id"),
                        rs.getString("source_lyrics_id"),
                        rs.getString("language"),
                        rs.getString("provider_id"),
                        rs.getString("plain_text"),
                        toInstant(rs.getTimestamp("updated_at"))),
                recordingId, MOCK_PROVIDER_PREFIX + "%");
        return headers.isEmpty() ? Optional.empty() : Optional.of(toStored(recordingId, headers.get(0)));
    }

    /** 按 kind + language + provider 精确读取某个变体，实现多语言与多 Provider 隔离 */
    public Optional<StoredLyrics> findVariant(String recordingId, String kind, String language,
                                              String providerId) {
        if (!VARIANT_KINDS.contains(kind) || language == null || providerId == null || providerId.isBlank()) {
            return Optional.empty();
        }
        List<StoredHeader> headers = jdbcTemplate.query(
                "SELECT id, source_lyrics_id, language, provider_id, plain_text, updated_at FROM lyrics "
                        + "WHERE recording_id = ? AND kind = ? AND language = ? AND provider_id = ? "
                        + "AND LOWER(provider_id) NOT LIKE ? "
                        + "ORDER BY updated_at DESC, id DESC LIMIT 1",
                (rs, rowNum) -> new StoredHeader(
                        rs.getString("id"),
                        rs.getString("source_lyrics_id"),
                        rs.getString("language"),
                        rs.getString("provider_id"),
                        rs.getString("plain_text"),
                        toInstant(rs.getTimestamp("updated_at"))),
                recordingId, kind, language, providerId, MOCK_PROVIDER_PREFIX + "%");
        return headers.isEmpty() ? Optional.empty() : Optional.of(toStored(recordingId, headers.get(0)));
    }

    public Optional<StoredLyrics> save(String recordingId, String language, String providerId,
                                       String plainText, List<LyricLineDTO> lines) {
        if (providerId == null || providerId.isBlank() || isMock(providerId)) {
            return Optional.empty();
        }
        String cleanedPlain = blankToNull(plainText);
        List<LyricLineDTO> cleanedLines = lines == null ? List.of() : lines;
        if (cleanedPlain == null && cleanedLines.isEmpty()) {
            return Optional.empty();
        }
        List<LyricsConsistencyService.LyricLineInput> inputs = new ArrayList<>();
        int lineNo = 1;
        for (LyricLineDTO line : cleanedLines) {
            if (line == null || line.text() == null || line.text().isBlank()) {
                continue;
            }
            inputs.add(new LyricsConsistencyService.LyricLineInput(
                    lineNo++, line.startMs(), line.endMs(), line.text()));
        }
        try {
            consistencyService.createLyrics(recordingId, null, KIND_ORIGINAL, language, providerId,
                    cleanedPlain, inputs);
        } catch (DataIntegrityViolationException e) {
            log.debug("歌词已存在，复用既有记录 recordingId={} provider={}", recordingId, providerId);
        }
        return find(recordingId);
    }

    /**
     * 保存翻译或音译变体：保留原行号与时间戳；同一 (recording, kind, language, provider) 幂等。
     * <p>只有原文版本变化（sourceLyricsId 不一致）时才替换同一缓存键的旧记录，
     * 不会影响其他语言版本、其他 Provider 或原文。</p>
     */
    public Optional<StoredLyrics> saveVariant(String recordingId, String sourceLyricsId, String kind,
                                              String language, String providerId, String plainText,
                                              List<LyricLineDTO> lines) {
        if (!VARIANT_KINDS.contains(kind) || providerId == null || providerId.isBlank()
                || isMock(providerId) || language == null || language.isBlank()) {
            return Optional.empty();
        }
        String cleanedPlain = blankToNull(plainText);
        List<LyricLineDTO> cleanedLines = lines == null ? List.of() : lines;
        if (cleanedPlain == null && cleanedLines.isEmpty()) {
            return Optional.empty();
        }
        Optional<StoredLyrics> existing = findVariant(recordingId, kind, language, providerId);
        if (existing.isPresent()) {
            StoredLyrics value = existing.get();
            boolean sameSource = sourceLyricsId == null || value.sourceLyricsId() == null
                    || sourceLyricsId.equals(value.sourceLyricsId());
            if (sameSource) {
                return existing;
            }
            jdbcTemplate.update("DELETE FROM lyrics WHERE id = ?", value.lyricsId());
        }
        List<LyricsConsistencyService.LyricLineInput> inputs = new ArrayList<>();
        for (LyricLineDTO line : cleanedLines) {
            if (line == null || line.text() == null || line.text().isBlank()) {
                continue;
            }
            int lineNo = line.lineNo() > 0 ? line.lineNo() : inputs.size() + 1;
            inputs.add(new LyricsConsistencyService.LyricLineInput(
                    lineNo, line.startMs(), line.endMs(), line.text()));
        }
        try {
            consistencyService.createLyrics(recordingId, sourceLyricsId, kind, language, providerId,
                    cleanedPlain, inputs);
        } catch (DataIntegrityViolationException e) {
            log.debug("歌词变体已存在，复用既有记录 recordingId={} kind={} language={} provider={}",
                    recordingId, kind, language, providerId);
        }
        return findVariant(recordingId, kind, language, providerId);
    }

    private StoredLyrics toStored(String recordingId, StoredHeader header) {
        List<LyricLineDTO> lines = jdbcTemplate.query(
                "SELECT line_no, start_ms, end_ms, text FROM lyric_line "
                        + "WHERE lyrics_id = ? ORDER BY line_no ASC",
                (rs, rowNum) -> new LyricLineDTO(
                        rs.getInt("line_no"),
                        rs.getObject("start_ms", Integer.class),
                        rs.getObject("end_ms", Integer.class),
                        rs.getString("text")),
                header.id());
        return new StoredLyrics(header.id(), recordingId, header.sourceLyricsId(), header.language(),
                header.providerId(), blankToNull(header.plainText()), lines, header.updatedAt());
    }

    private static boolean isMock(String providerId) {
        return providerId.toLowerCase(Locale.ROOT).startsWith(MOCK_PROVIDER_PREFIX);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private record StoredHeader(String id, String sourceLyricsId, String language,
                                String providerId, String plainText, Instant updatedAt) {
    }
}
