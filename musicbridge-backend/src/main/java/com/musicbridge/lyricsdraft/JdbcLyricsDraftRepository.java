package com.musicbridge.lyricsdraft;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 歌词草稿 JDBC 仓储。
 */
@Repository
public class JdbcLyricsDraftRepository implements LyricsDraftRepository {

    private static final String COLUMNS = "id, user_id, recording_id, draft_type, status, content, "
            + "target_language, provider_id, model, theme, mood, style, structure, created_at, updated_at ";

    private final JdbcTemplate jdbcTemplate;

    public JdbcLyricsDraftRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void insert(LyricsDraftRecord draft) {
        jdbcTemplate.update("INSERT INTO lyrics_draft (id, user_id, recording_id, draft_type, status, content, "
                        + "target_language, provider_id, model, theme, mood, style, structure, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                draft.id(), draft.userId(), draft.recordingId(), draft.draftType(), draft.status(),
                draft.content(), draft.targetLanguage(), draft.providerId(), draft.model(), draft.theme(),
                draft.mood(), draft.style(), draft.structure(), timestamp(draft.createdAt()),
                timestamp(draft.updatedAt()));
    }

    @Override
    public Optional<LyricsDraftRecord> findByIdAndUserId(String draftId, String userId) {
        return jdbcTemplate.query("SELECT " + COLUMNS + "FROM lyrics_draft WHERE id = ? AND user_id = ?",
                ROW_MAPPER, draftId, userId).stream().findFirst();
    }

    @Override
    public List<LyricsDraftRecord> findPage(String userId, String recordingId, int offset, int limit) {
        if (recordingId == null) {
            return jdbcTemplate.query("SELECT " + COLUMNS + "FROM lyrics_draft WHERE user_id = ? "
                    + "ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?", ROW_MAPPER, userId, limit, offset);
        }
        return jdbcTemplate.query("SELECT " + COLUMNS + "FROM lyrics_draft WHERE user_id = ? AND recording_id = ? "
                + "ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?", ROW_MAPPER,
                userId, recordingId, limit, offset);
    }

    @Override
    public long count(String userId, String recordingId) {
        Long count;
        if (recordingId == null) {
            count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM lyrics_draft WHERE user_id = ?", Long.class, userId);
        } else {
            count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM lyrics_draft WHERE user_id = ? AND recording_id = ?",
                    Long.class, userId, recordingId);
        }
        return count == null ? 0 : count;
    }

    @Override
    public boolean updateContent(String draftId, String userId, String content, Instant updatedAt) {
        return jdbcTemplate.update("UPDATE lyrics_draft SET content = ?, status = 'EDITED', updated_at = ? "
                        + "WHERE id = ? AND user_id = ?",
                content, timestamp(updatedAt), draftId, userId) > 0;
    }

    @Override
    public boolean deleteByIdAndUserId(String draftId, String userId) {
        return jdbcTemplate.update("DELETE FROM lyrics_draft WHERE id = ? AND user_id = ?",
                draftId, userId) > 0;
    }

    private final RowMapper<LyricsDraftRecord> ROW_MAPPER = (rs, rowNum) -> new LyricsDraftRecord(
            rs.getString("id"),
            rs.getString("user_id"),
            rs.getString("recording_id"),
            rs.getString("draft_type"),
            rs.getString("status"),
            rs.getString("content"),
            rs.getString("target_language"),
            rs.getString("provider_id"),
            rs.getString("model"),
            rs.getString("theme"),
            rs.getString("mood"),
            rs.getString("style"),
            rs.getString("structure"),
            instant(rs.getTimestamp("created_at")),
            instant(rs.getTimestamp("updated_at")));

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
