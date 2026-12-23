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

/**
 * 歌词持久化：复用既有 lyrics / lyric_line 表与 LyricsConsistencyService 的跨表一致性校验。
 * <p>只读与写入都排除 mock-* Provider，避免示例歌词被当作正式结果复用。</p>
 */
@Service
public class LyricsStore {

    private static final Logger log = LoggerFactory.getLogger(LyricsStore.class);
    private static final String KIND_ORIGINAL = "ORIGINAL";
    private static final String MOCK_PROVIDER_PREFIX = "mock";

    private final JdbcTemplate jdbcTemplate;
    private final LyricsConsistencyService consistencyService;

    public LyricsStore(JdbcTemplate jdbcTemplate, LyricsConsistencyService consistencyService) {
        this.jdbcTemplate = jdbcTemplate;
        this.consistencyService = consistencyService;
    }

    public Optional<StoredLyrics> find(String recordingId) {
        List<StoredHeader> headers = jdbcTemplate.query(
                "SELECT id, language, provider_id, plain_text, updated_at FROM lyrics "
                        + "WHERE recording_id = ? AND kind = 'ORIGINAL' "
                        + "AND LOWER(provider_id) NOT LIKE ? "
                        + "ORDER BY updated_at DESC, id DESC LIMIT 1",
                (rs, rowNum) -> new StoredHeader(
                        rs.getString("id"),
                        rs.getString("language"),
                        rs.getString("provider_id"),
                        rs.getString("plain_text"),
                        toInstant(rs.getTimestamp("updated_at"))),
                recordingId, MOCK_PROVIDER_PREFIX + "%");
        if (headers.isEmpty()) {
            return Optional.empty();
        }
        StoredHeader header = headers.get(0);
        List<LyricLineDTO> lines = jdbcTemplate.query(
                "SELECT line_no, start_ms, end_ms, text FROM lyric_line "
                        + "WHERE lyrics_id = ? ORDER BY line_no ASC",
                (rs, rowNum) -> new LyricLineDTO(
                        rs.getInt("line_no"),
                        rs.getObject("start_ms", Integer.class),
                        rs.getObject("end_ms", Integer.class),
                        rs.getString("text")),
                header.id());
        return Optional.of(new StoredLyrics(header.id(), recordingId, header.language(),
                header.providerId(), blankToNull(header.plainText()), lines, header.updatedAt()));
    }

    public Optional<StoredLyrics> save(String recordingId, String language, String providerId,
                                       String plainText, List<LyricLineDTO> lines) {
        if (providerId == null || providerId.isBlank()
                || providerId.toLowerCase(Locale.ROOT).startsWith(MOCK_PROVIDER_PREFIX)) {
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
            consistencyService.createLyrics(recordingId, KIND_ORIGINAL, language, providerId,
                    cleanedPlain, inputs);
        } catch (DataIntegrityViolationException e) {
            log.debug("歌词已存在，复用既有记录 recordingId={} provider={}", recordingId, providerId);
        }
        return find(recordingId);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private record StoredHeader(String id, String language, String providerId,
                                String plainText, Instant updatedAt) {
    }
}
