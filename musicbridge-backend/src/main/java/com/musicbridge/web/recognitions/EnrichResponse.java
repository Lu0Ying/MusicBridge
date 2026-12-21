package com.musicbridge.web.recognitions;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.musicbridge.metadata.enrich.CandidateEnrichment;
import com.musicbridge.metadata.enrich.CoverDescriptor;
import com.musicbridge.metadata.fusion.FusedMetadata;
import com.musicbridge.metadata.fusion.FusionConflict;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * {@code POST .../candidates/{candidateId}/enrich} 响应（契约 §3.3）。
 * <p>全局 Jackson 配置是 {@code non_null}，而本接口要求"不可用时字段显式为 null、不得省略"，
 * 因此整棵响应树都显式声明 {@code ALWAYS}。</p>
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record EnrichResponse(String recognitionId,
                             String candidateId,
                             String matchStatus,
                             Double confidence,
                             MetadataPayload metadata,
                             CoverPayload cover,
                             Map<String, String> provenance,
                             List<ConflictPayload> conflicts,
                             boolean cached,
                             Instant generatedAt) {

    public static EnrichResponse from(CandidateEnrichment enrichment) {
        return new EnrichResponse(enrichment.recognitionId(), enrichment.candidateId(),
                enrichment.matchStatus().name(), enrichment.confidence(),
                MetadataPayload.from(enrichment.metadata()),
                CoverPayload.from(enrichment.cover()),
                enrichment.provenance(),
                enrichment.conflicts().stream().map(ConflictPayload::from).toList(),
                enrichment.cached(), enrichment.generatedAt());
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record MetadataPayload(String title,
                                  List<String> artists,
                                  String album,
                                  LocalDate releaseDate,
                                  Integer durationMs,
                                  String isrc,
                                  String recordingMbid,
                                  String releaseMbid,
                                  String storePageUrl) {

        static MetadataPayload from(FusedMetadata metadata) {
            if (metadata == null) {
                return null;
            }
            return new MetadataPayload(metadata.title(), metadata.artists(), metadata.album(),
                    metadata.releaseDate(), metadata.durationMs(), metadata.isrc(),
                    metadata.recordingMbid(), metadata.releaseMbid(), metadata.storePageUrl());
        }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record CoverPayload(boolean available, String url, Integer size, String source, String reason) {

        static CoverPayload from(CoverDescriptor descriptor) {
            if (descriptor == null) {
                return new CoverPayload(false, null, null, null, "COVER_NOT_FOUND");
            }
            return new CoverPayload(descriptor.available(), descriptor.url(), descriptor.size(),
                    descriptor.source(), descriptor.reason());
        }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ConflictPayload(String field, Object chosen, Object rejected, String source, String reason) {

        static ConflictPayload from(FusionConflict conflict) {
            return new ConflictPayload(conflict.field(), conflict.chosen(), conflict.rejected(),
                    conflict.source(), conflict.reason());
        }
    }
}
