package com.musicbridge.metadata.enrich;

import com.musicbridge.metadata.fusion.FusedMetadata;
import com.musicbridge.metadata.fusion.FusionConflict;
import com.musicbridge.metadata.fusion.MatchStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 候选补全结果（业务视图）。Controller 只负责把它翻译成 JSON 契约形状。
 */
public record CandidateEnrichment(String recognitionId,
                                  String candidateId,
                                  MatchStatus matchStatus,
                                  Double confidence,
                                  FusedMetadata metadata,
                                  Map<String, String> provenance,
                                  List<FusionConflict> conflicts,
                                  CoverDescriptor cover,
                                  boolean cached,
                                  Instant generatedAt) {
}
