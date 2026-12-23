package com.musicbridge.playlist;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.library.LibraryRecordingRow;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * 歌单 JDBC 仓储。
 * <p>查询歌单歌曲时复用曲库四层读取规则：无关联发行返回 null，不伪造。</p>
 */
@Repository
public class JdbcPlaylistRepository implements PlaylistRepository {

    private static final String SUMMARY_SQL = "SELECT p.id, p.user_id, p.title, p.created_at, p.updated_at, "
            + "(SELECT COUNT(*) FROM playlist_item pi WHERE pi.playlist_id = p.id) AS item_count "
            + "FROM playlist p ";

    private static final String ITEM_SELECT = "SELECT pi.id AS playlist_item_id, "
            + "pi.added_at AS playlist_added_at, pi.sort_key AS sort_key, "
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

    private static final String ITEM_FROM = "FROM playlist_item pi "
            + "JOIN playlist p ON p.id = pi.playlist_id "
            + "JOIN recording r ON r.id = pi.recording_id "
            + "JOIN work w ON w.id = r.work_id "
            + "LEFT JOIN release_track rt ON rt.id = ("
            + "  SELECT rt2.id FROM release_track rt2 WHERE rt2.recording_id = r.id "
            + "  ORDER BY rt2.disc_number ASC, rt2.track_number ASC, rt2.id ASC LIMIT 1) "
            + "LEFT JOIN `release` rel ON rel.id = rt.release_id "
            + "LEFT JOIN user_library ul ON ul.user_id = p.user_id AND ul.recording_id = r.id ";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public JdbcPlaylistRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public List<PlaylistRecord> listByUser(String userId) {
        return jdbcTemplate.query(SUMMARY_SQL + "WHERE p.user_id = ? ORDER BY p.updated_at DESC, p.id DESC",
                PLAYLIST_MAPPER, userId);
    }

    @Override
    public Optional<PlaylistRecord> findOwned(String userId, String playlistId) {
        return jdbcTemplate.query(SUMMARY_SQL + "WHERE p.user_id = ? AND p.id = ?",
                PLAYLIST_MAPPER, userId, playlistId).stream().findFirst();
    }

    @Override
    public void insertPlaylist(String id, String userId, String title, Instant now) {
        jdbcTemplate.update("INSERT INTO playlist (id, user_id, title, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?)",
                id, userId, title, Timestamp.from(now), Timestamp.from(now));
    }

    @Override
    public int updateTitle(String userId, String playlistId, String title, Instant now) {
        return jdbcTemplate.update("UPDATE playlist SET title = ?, updated_at = ? "
                        + "WHERE id = ? AND user_id = ?",
                title, Timestamp.from(now), playlistId, userId);
    }

    @Override
    public int deletePlaylist(String userId, String playlistId) {
        return jdbcTemplate.update("DELETE FROM playlist WHERE id = ? AND user_id = ?", playlistId, userId);
    }

    @Override
    public int touchPlaylist(String playlistId, Instant now) {
        return jdbcTemplate.update("UPDATE playlist SET updated_at = ? WHERE id = ?",
                Timestamp.from(now), playlistId);
    }

    @Override
    public boolean isInUserLibrary(String userId, String recordingId) {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_library "
                        + "WHERE user_id = ? AND recording_id = ?",
                Integer.class, userId, recordingId);
        return count != null && count > 0;
    }

    @Override
    public Optional<PlaylistItemRecord> findItem(String playlistId, String recordingId) {
        return jdbcTemplate.query("SELECT id, playlist_id, recording_id, sort_key, added_at "
                        + "FROM playlist_item WHERE playlist_id = ? AND recording_id = ?",
                ITEM_RECORD_MAPPER, playlistId, recordingId).stream().findFirst();
    }

    @Override
    public boolean insertItem(String id, String playlistId, String recordingId, String sortKey, Instant now) {
        try {
            jdbcTemplate.update("INSERT INTO playlist_item "
                            + "(id, playlist_id, recording_id, sort_key, added_at) VALUES (?, ?, ?, ?, ?)",
                    id, playlistId, recordingId, sortKey, Timestamp.from(now));
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    @Override
    public int deleteItem(String playlistId, String recordingId) {
        return jdbcTemplate.update("DELETE FROM playlist_item WHERE playlist_id = ? AND recording_id = ?",
                playlistId, recordingId);
    }

    @Override
    public List<PlaylistItemSongRow> findItems(String userId, String playlistId, int offset, int limit) {
        return jdbcTemplate.query(ITEM_SELECT + ITEM_FROM
                        + "WHERE p.user_id = ? AND p.id = ? "
                        + "ORDER BY pi.sort_key ASC, pi.added_at ASC, pi.id ASC LIMIT ? OFFSET ?",
                SONG_ROW_MAPPER, userId, playlistId, limit, offset);
    }

    @Override
    public long countItems(String playlistId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM playlist_item WHERE playlist_id = ?", Long.class, playlistId);
        return count == null ? 0 : count;
    }

    private final RowMapper<PlaylistRecord> PLAYLIST_MAPPER = (rs, rowNum) -> new PlaylistRecord(
            rs.getString("id"),
            rs.getString("user_id"),
            rs.getString("title"),
            toInstant(rs.getTimestamp("created_at")),
            toInstant(rs.getTimestamp("updated_at")),
            rs.getInt("item_count"));

    private final RowMapper<PlaylistItemRecord> ITEM_RECORD_MAPPER = (rs, rowNum) -> new PlaylistItemRecord(
            rs.getString("id"),
            rs.getString("playlist_id"),
            rs.getString("recording_id"),
            rs.getString("sort_key"),
            toInstant(rs.getTimestamp("added_at")));

    private final RowMapper<PlaylistItemSongRow> SONG_ROW_MAPPER = (rs, rowNum) -> {
        LibraryRecordingRow row = new LibraryRecordingRow(
                toInstant(rs.getTimestamp("playlist_added_at")),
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
        return new PlaylistItemSongRow(
                rs.getString("playlist_item_id"),
                toInstant(rs.getTimestamp("playlist_added_at")),
                rs.getString("sort_key"),
                row);
    };

    private List<String> readStringList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Playlist recording artists 解析失败", e);
        }
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static LocalDate toLocalDate(Date date) {
        return date == null ? null : date.toLocalDate();
    }
}
