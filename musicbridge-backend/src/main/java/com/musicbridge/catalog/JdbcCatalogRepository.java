package com.musicbridge.catalog;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * 目录写入口 JDBC 实现。
 */
@Repository
public class JdbcCatalogRepository implements CatalogRepository {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public JdbcCatalogRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public Optional<String> findRecordingIdByExternalId(String idType, String idValue) {
        return jdbcTemplate.query("SELECT entity_id FROM external_ref "
                        + "WHERE entity_type = 'RECORDING' AND id_type = ? AND id_value = ? LIMIT 1",
                (rs, rowNum) -> rs.getString("entity_id"), idType, idValue).stream().findFirst();
    }

    @Override
    public void insertWork(CatalogWorkRecord work) {
        jdbcTemplate.update("INSERT INTO work "
                        + "(id, title, is_local_placeholder, language, source_provider, source_record_id, retrieved_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                work.id(), work.title(), work.localPlaceholder() ? 1 : 0, work.language(),
                work.sourceProvider(), work.sourceRecordId(), Timestamp.from(work.retrievedAt()));
    }

    @Override
    public void insertRecording(CatalogRecordingRecord recording) {
        jdbcTemplate.update("INSERT INTO recording "
                        + "(id, work_id, title, artist_credits, duration_ms, version_type, source_provider, "
                        + "source_record_id, retrieved_at) VALUES (?, ?, ?, CAST(? AS JSON), ?, ?, ?, ?, ?)",
                recording.id(), recording.workId(), recording.title(), writeJson(recording.artists()),
                recording.durationMs(), recording.versionType(), recording.sourceProvider(),
                recording.sourceRecordId(), Timestamp.from(recording.retrievedAt()));
    }

    @Override
    public void insertRelease(CatalogReleaseRecord release) {
        jdbcTemplate.update("INSERT INTO `release` "
                        + "(id, title, release_date, country, status, medium_format, is_local_placeholder, "
                        + "source_provider, source_record_id, retrieved_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                release.id(), release.title(),
                release.releaseDate() == null ? null : Date.valueOf(release.releaseDate()),
                release.country(), release.status(), release.mediumFormat(),
                release.localPlaceholder() ? 1 : 0, release.sourceProvider(),
                release.sourceRecordId(), Timestamp.from(release.retrievedAt()));
    }

    @Override
    public void insertReleaseTrack(CatalogReleaseTrackRecord track) {
        jdbcTemplate.update("INSERT INTO release_track "
                        + "(id, release_id, recording_id, disc_number, track_number, position, duration_ms) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                track.id(), track.releaseId(), track.recordingId(), track.discNumber(),
                track.trackNumber(), track.position(), track.durationMs());
    }

    @Override
    public void insertExternalRef(ExternalRefRecord ref) {
        jdbcTemplate.update("INSERT INTO external_ref "
                        + "(id, entity_type, entity_id, id_type, id_value, source_provider, is_primary, "
                        + "source_record_id, source_license, retrieved_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE id = id",
                ref.id() == null ? UUID.randomUUID().toString() : ref.id(), ref.entityType(), ref.entityId(),
                ref.idType(), ref.idValue(), ref.sourceProvider(), ref.primary() ? 1 : 0,
                ref.sourceRecordId(), ref.sourceLicense(),
                ref.retrievedAt() == null ? null : Timestamp.from(ref.retrievedAt()));
    }

    @Override
    public void addToUserLibrary(String userId, String recordingId, Instant addedAt, String source) {
        jdbcTemplate.update("INSERT INTO user_library (id, user_id, recording_id, added_at, source, favorite) "
                        + "VALUES (?, ?, ?, ?, ?, 0) ON DUPLICATE KEY UPDATE id = id",
                UUID.randomUUID().toString(), userId, recordingId, Timestamp.from(addedAt), source);
    }

    @Override
    public boolean isInUserLibrary(String userId, String recordingId) {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_library "
                + "WHERE user_id = ? AND recording_id = ?", Integer.class, userId, recordingId);
        return count != null && count > 0;
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Recording artists 序列化失败", e);
        }
    }
}
