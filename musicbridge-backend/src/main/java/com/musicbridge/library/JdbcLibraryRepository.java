package com.musicbridge.library;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 曲库只读 JDBC 实现。
 * <p>同一 Recording 命中多条 release_track 时，按 disc/track/id 升序取第一条，保证结果确定；
 * Release/ReleaseTrack 关联缺失时为 null，不伪造四层关联。</p>
 */
@Repository
public class JdbcLibraryRepository implements LibraryRepository {

    private static final String SELECT_COLUMNS = "SELECT ul.added_at AS added_at, "
            + "ul.favorite AS favorite, ul.source AS source, r.id AS recording_id, "
            + "r.title AS recording_title, r.artist_credits AS artist_credits, "
            + "r.duration_ms AS recording_duration_ms, r.version_type AS version_type, "
            + "w.id AS work_id, w.title AS work_title, w.language AS work_language, "
            + "w.is_local_placeholder AS work_local_placeholder, "
            + "rt.id AS release_track_id, rt.disc_number AS disc_number, rt.track_number AS track_number, "
            + "rt.position AS track_position, rt.duration_ms AS track_duration_ms, "
            + "rel.id AS release_id, rel.title AS release_title, rel.release_date AS release_date, "
            + "rel.country AS release_country, rel.status AS release_status, "
            + "rel.medium_format AS medium_format, "
            + "rel.is_local_placeholder AS release_local_placeholder ";
    private static final String FROM_CLAUSE = "FROM user_library ul "
            + "JOIN recording r ON r.id = ul.recording_id "
            + "JOIN work w ON w.id = r.work_id "
            + "LEFT JOIN release_track rt ON rt.id = ("
            + "  SELECT rt2.id FROM release_track rt2 WHERE rt2.recording_id = r.id "
            + "  ORDER BY rt2.disc_number ASC, rt2.track_number ASC, rt2.id ASC LIMIT 1) "
            + "LEFT JOIN `release` rel ON rel.id = rt.release_id ";
    private static final String PAGE_SQL = SELECT_COLUMNS + FROM_CLAUSE
            + "WHERE ul.user_id = ? ORDER BY ul.added_at DESC, ul.id DESC LIMIT ? OFFSET ?";
    private static final String DETAIL_SQL = SELECT_COLUMNS + FROM_CLAUSE
            + "WHERE ul.user_id = ? AND ul.recording_id = ?";
    private static final String FAVORITES_PAGE_SQL = SELECT_COLUMNS + FROM_CLAUSE
            + "WHERE ul.user_id = ? AND ul.favorite = 1 ORDER BY ul.added_at DESC, ul.id DESC LIMIT ? OFFSET ?";
    private static final String FAVORITES_COUNT_SQL = "SELECT COUNT(*) FROM user_library "
            + "WHERE user_id = ? AND favorite = 1";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public JdbcLibraryRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public List<LibraryRecordingRow> findPage(String userId, int offset, int limit) {
        return jdbcTemplate.query(PAGE_SQL, ROW_MAPPER, userId, limit, offset);
    }

    @Override
    public Optional<LibraryRecordingRow> findDetail(String userId, String recordingId) {
        return jdbcTemplate.query(DETAIL_SQL, ROW_MAPPER, userId, recordingId).stream().findFirst();
    }

    @Override
    public long count(String userId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_library WHERE user_id = ?", Long.class, userId);
        return count == null ? 0 : count;
    }

    @Override
    public List<LibraryRecordingRow> findFavoritesPage(String userId, int offset, int limit) {
        return jdbcTemplate.query(FAVORITES_PAGE_SQL, ROW_MAPPER, userId, limit, offset);
    }

    @Override
    public long countFavorites(String userId) {
        Long count = jdbcTemplate.queryForObject(FAVORITES_COUNT_SQL, Long.class, userId);
        return count == null ? 0 : count;
    }

    @Override
    public boolean updateFavorite(String userId, String recordingId, boolean favorite) {
        int updated = jdbcTemplate.update(
                "UPDATE user_library SET favorite = ? WHERE user_id = ? AND recording_id = ?",
                favorite ? 1 : 0, userId, recordingId);
        if (updated > 0) {
            return true;
        }
        // MySQL 在值未变化时可能返回 0；用存在性查询区分“已幂等命中”与“不属于当前用户”
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_library "
                        + "WHERE user_id = ? AND recording_id = ?",
                Integer.class, userId, recordingId);
        return count != null && count > 0;
    }

    @Override
    public boolean remove(String userId, String recordingId) {
        int deleted = jdbcTemplate.update(
                "DELETE FROM user_library WHERE user_id = ? AND recording_id = ?", userId, recordingId);
        if (deleted == 0) {
            return false;
        }
        // 歌单条目以曲库歌曲为前提，移出曲库时一并清理当前用户歌单中的对应条目
        jdbcTemplate.update("DELETE FROM playlist_item WHERE recording_id = ? "
                        + "AND playlist_id IN (SELECT id FROM playlist WHERE user_id = ?)",
                recordingId, userId);
        // 解除当前用户网页上下文与已移除歌曲的关联，避免留下失效链接
        jdbcTemplate.update("UPDATE web_context SET recording_id = NULL, "
                        + "updated_at = CURRENT_TIMESTAMP(3) WHERE user_id = ? AND recording_id = ?",
                userId, recordingId);
        return true;
    }

    @Override
    public Map<String, Map<String, String>> findExternalIds(Collection<String> recordingIds) {
        if (recordingIds == null || recordingIds.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(recordingIds.size(), "?"));
        Map<String, Map<String, String>> result = new LinkedHashMap<>();
        jdbcTemplate.query("SELECT entity_id, id_type, id_value FROM external_ref "
                        + "WHERE entity_type = 'RECORDING' AND entity_id IN (" + placeholders + ")",
                rs -> {
                    result.computeIfAbsent(rs.getString("entity_id"), key -> new LinkedHashMap<>())
                            .put(rs.getString("id_type"), rs.getString("id_value"));
                },
                recordingIds.toArray());
        return result;
    }

    private final RowMapper<LibraryRecordingRow> ROW_MAPPER = (rs, rowNum) -> new LibraryRecordingRow(
            toInstant(rs.getTimestamp("added_at")),
            rs.getBoolean("favorite"),
            rs.getString("source"),
            rs.getString("recording_id"),
            rs.getString("recording_title"),
            readStringList(rs.getString("artist_credits")),
            rs.getObject("recording_duration_ms", Integer.class),
            rs.getString("version_type"),
            rs.getString("work_id"),
            rs.getString("work_title"),
            rs.getString("work_language"),
            rs.getBoolean("work_local_placeholder"),
            rs.getString("release_track_id"),
            rs.getObject("disc_number", Integer.class),
            rs.getObject("track_number", Integer.class),
            rs.getObject("track_position", Integer.class),
            rs.getObject("track_duration_ms", Integer.class),
            rs.getString("release_id"),
            rs.getString("release_title"),
            toLocalDate(rs.getDate("release_date")),
            rs.getString("release_country"),
            rs.getString("release_status"),
            rs.getString("medium_format"),
            rs.getBoolean("release_local_placeholder"));

    private List<String> readStringList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Recording artists 解析失败", e);
        }
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static LocalDate toLocalDate(Date date) {
        return date == null ? null : date.toLocalDate();
    }
}
