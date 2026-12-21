package com.musicbridge.recognition;

import com.musicbridge.media.CoverService;
import com.musicbridge.metadata.enrich.CandidateEnrichment;
import com.musicbridge.metadata.fusion.MetadataFusionService;
import com.musicbridge.metadata.fusion.MatchStatus;
import com.musicbridge.provider.dto.MetadataRecord;
import com.musicbridge.provider.dto.RecordingDTO;
import com.musicbridge.provider.dto.ReleaseDTO;
import com.musicbridge.provider.dto.SourceRef;
import com.musicbridge.provider.dto.VersionType;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.manager.MetadataLookup;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.metadata.MetadataQuery;
import com.musicbridge.provider.recognition.RecognitionInputType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 补全编排：503 与 UNMATCHED 的边界、失败节流、封面探测降级、缓存标记。
 * <p>融合用真实实现，Provider 与封面探测用桩，确保断言的是"编排决策"而不是 mock 行为。</p>
 */
class CandidateEnrichServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-21T00:00:00Z");
    private static final String TASK_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String CANDIDATE_ID = "11111111-1111-4111-8111-111111111111";
    private static final String ISRC = "TW-A12-03-00001";
    private static final String ITUNES_COVER = "https://is1-ssl.mzstatic.com/image/thumb/x/100x100bb.jpg";

    private RecognitionRepository repository;
    private ProviderManager providerManager;
    private CoverService coverService;
    private MutableClock clock;
    private CandidateEnrichService service;

    @BeforeEach
    void setUp() {
        repository = mock(RecognitionRepository.class);
        providerManager = mock(ProviderManager.class);
        coverService = mock(CoverService.class);
        clock = new MutableClock(NOW);
        service = new CandidateEnrichService(
                new CandidateAccessService(repository, clock),
                providerManager,
                new MetadataFusionService(),
                coverService,
                new EnrichRateGuard(clock),
                clock);

        when(repository.findByIdAndUserId(TASK_ID, "local-user"))
                .thenReturn(Optional.of(task()));
        when(repository.findCandidates(TASK_ID)).thenReturn(List.of(candidate()));
        when(providerManager.hasAvailableMetadataProvider()).thenReturn(true);
    }

    @Test
    void noAvailableMetadataProviderReturns503() {
        when(providerManager.hasAvailableMetadataProvider()).thenReturn(false);

        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> service.enrich("local-user", TASK_ID, CANDIDATE_ID));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exception.status());
        assertEquals("METADATA_UNAVAILABLE", exception.code());
        assertTrue(exception.retryAfter());
        verify(providerManager, never()).lookupMetadataFrom(any(), any(), any());
    }

    @Test
    void providerTimeoutReturns503() {
        when(providerManager.lookupMetadataFrom(eq("musicbrainz"), any(), any()))
                .thenThrow(ProviderException.temporary("musicbrainz", "调用超时: 8000ms", null));
        when(providerManager.lookupMetadataFrom(eq("itunes"), any(), any()))
                .thenThrow(ProviderException.temporary("itunes", "调用超时: 8000ms", null));

        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> service.enrich("local-user", TASK_ID, CANDIDATE_ID));

        assertEquals("METADATA_UNAVAILABLE", exception.code());
        verify(coverService, never()).probe(any());
    }

    /**
     * 两家都明确答复"没有这首"时属于权威结论：必须 200 + UNMATCHED，
     * 不能因为 ProviderManager 以 NO_MATCH 异常表达"空结果"就误判成 503。
     */
    @Test
    void bothProvidersAnswerNoMatchReturnsUnmatched() {
        when(providerManager.lookupMetadataFrom(eq("musicbrainz"), any(), any()))
                .thenThrow(ProviderException.noMatch("musicbrainz", "Provider 返回空结果"));
        when(providerManager.lookupMetadataFrom(eq("itunes"), any(), any()))
                .thenThrow(ProviderException.noMatch("itunes", "Provider 返回空结果"));
        when(coverService.probe(any())).thenReturn(new CoverService.CoverProbe(false, null, null,
                "COVER_NOT_FOUND"));

        CandidateEnrichment enrichment = service.enrich("local-user", TASK_ID, CANDIDATE_ID);

        assertEquals(MatchStatus.UNMATCHED, enrichment.matchStatus());
        assertNull(enrichment.confidence());
        assertEquals("晴天", enrichment.metadata().title());
        assertEquals("RECOGNITION_CANDIDATE", enrichment.provenance().get("title"));
        assertEquals("RECOGNITION_CANDIDATE", enrichment.provenance().get("durationMs"));
        assertTrue(enrichment.conflicts().isEmpty());
        assertFalse(enrichment.cover().available());
        assertEquals("COVER_NOT_FOUND", enrichment.cover().reason());
        assertNull(enrichment.cover().url());
    }

    /**
     * MusicBrainz 命中但艺人不对（实测《晴天》首条是陈松伶）→ 不得判为匹配；
     * 同时 iTunes 不可用，说明有来源没答上来，此时不许声称"确认不是同一首"，必须 503。
     */
    @Test
    void highScoreButWrongArtistWithFailedSourceReturns503() {
        when(repository.findCandidates(TASK_ID)).thenReturn(List.of(candidateWithoutIds()));
        when(providerManager.lookupMetadataFrom(eq("musicbrainz"), any(), any()))
                .thenReturn(new MetadataLookup(record("mb-1", "晴天", List.of("陳松伶"), null, 269_000), false));
        when(providerManager.lookupMetadataFrom(eq("itunes"), any(), any()))
                .thenThrow(ProviderException.temporary("itunes", "调用超时: 8000ms", null));

        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> service.enrich("local-user", TASK_ID, CANDIDATE_ID));

        assertEquals("METADATA_UNAVAILABLE", exception.code());
    }

    /** 艺人不对但两家都给了权威答复 → UNMATCHED，且回填候选原值 */
    @Test
    void wrongArtistWithAuthoritativeAnswerReturnsUnmatched() {
        when(repository.findCandidates(TASK_ID)).thenReturn(List.of(candidateWithoutIds()));
        when(providerManager.lookupMetadataFrom(eq("musicbrainz"), any(), any()))
                .thenReturn(new MetadataLookup(record("mb-1", "晴天", List.of("陳松伶"), null, 200_000), false));
        when(providerManager.lookupMetadataFrom(eq("itunes"), any(), any()))
                .thenThrow(ProviderException.noMatch("itunes", "Provider 返回空结果"));
        when(coverService.probe(any())).thenReturn(new CoverService.CoverProbe(false, null, null,
                "COVER_NOT_FOUND"));

        CandidateEnrichment enrichment = service.enrich("local-user", TASK_ID, CANDIDATE_ID);

        assertEquals(MatchStatus.UNMATCHED, enrichment.matchStatus());
        assertEquals(List.of("周杰倫"), enrichment.metadata().artists());
        assertEquals("RECOGNITION_CANDIDATE", enrichment.provenance().get("artists"));
    }

    /** 两侧 ISRC 都存在但不相等 → 不得强行合并，暴露冲突并保持 UNMATCHED */
    @Test
    void conflictingIsrcIsNotMerged() {
        when(providerManager.lookupMetadataFrom(eq("musicbrainz"), any(), any()))
                .thenReturn(new MetadataLookup(record("mb-1", "晴天", List.of("周杰倫"), "TW-A12-03-99999",
                        269_000), false));
        when(providerManager.lookupMetadataFrom(eq("itunes"), any(), any()))
                .thenThrow(ProviderException.noMatch("itunes", "Provider 返回空结果"));
        when(coverService.probe(any())).thenReturn(new CoverService.CoverProbe(false, null, null,
                "COVER_NOT_FOUND"));

        CandidateEnrichment enrichment = service.enrich("local-user", TASK_ID, CANDIDATE_ID);

        assertEquals(MatchStatus.UNMATCHED, enrichment.matchStatus());
        assertFalse(enrichment.conflicts().isEmpty());
        assertEquals("isrc", enrichment.conflicts().get(0).field());
        assertEquals("IDENTIFIER_MISMATCH", enrichment.conflicts().get(0).reason());
        assertEquals(ISRC, enrichment.conflicts().get(0).chosen());
        assertEquals("TW-A12-03-99999", enrichment.conflicts().get(0).rejected());
        // 契约：isrc 仅来自 MusicBrainz；本轮 MusicBrainz 命中项已被判定为不同录音，不得回填其标识符
        assertNull(enrichment.metadata().isrc());
        assertNull(enrichment.metadata().recordingMbid());
    }

    @Test
    void matchingIsrcReturnsMatchedWithHighConfidence() {
        when(providerManager.lookupMetadataFrom(eq("musicbrainz"), any(), any()))
                .thenReturn(new MetadataLookup(record("mb-1", "晴天", List.of("周杰倫"), ISRC, 269_000), false));
        when(providerManager.lookupMetadataFrom(eq("itunes"), any(), any()))
                .thenReturn(new MetadataLookup(itunesRecord("晴天", List.of("周杰倫"), 269_000), false));
        when(coverService.probe(any())).thenReturn(new CoverService.CoverProbe(true, "ITUNES", 500, null));

        CandidateEnrichment enrichment = service.enrich("local-user", TASK_ID, CANDIDATE_ID);

        assertEquals(MatchStatus.MATCHED, enrichment.matchStatus());
        assertEquals(0.95, enrichment.confidence());
        assertEquals("mb-1", enrichment.metadata().recordingMbid());
        assertEquals("MUSICBRAINZ", enrichment.provenance().get("title"));
    }

    /**
     * 缺口 2 回归：候选带 ISRC 时只发一次 ISRC 检索，MusicBrainz 明确答复没有也**不回退标题检索**。
     * 理由（实测见 evidence/m2/mb-search.json）：MB 的标题命中是 2024 日本巡演版，
     * 回退会用它覆盖 iTunes 已核实的专辑与发行日期，且本地限流 1 req/s 不允许紧邻二次请求。
     */
    @Test
    void isrcQueryIsSentOnceAndNotRetriedByTitle() {
        when(providerManager.lookupMetadataFrom(eq("musicbrainz"), any(), any()))
                .thenThrow(ProviderException.noMatch("musicbrainz", "Provider 返回空结果"));
        when(providerManager.lookupMetadataFrom(eq("itunes"), any(), any()))
                .thenReturn(new MetadataLookup(itunesRecord("晴天", List.of("周杰倫"), 269_000), false));
        when(coverService.probe(any())).thenReturn(new CoverService.CoverProbe(false, null, null,
                "COVER_NOT_FOUND"));

        CandidateEnrichment enrichment = service.enrich("local-user", TASK_ID, CANDIDATE_ID);

        ArgumentCaptor<MetadataQuery> queries = ArgumentCaptor.forClass(MetadataQuery.class);
        verify(providerManager, times(1)).lookupMetadataFrom(eq("musicbrainz"), queries.capture(), any());
        assertEquals(ISRC, queries.getValue().isrc());
        assertNull(queries.getValue().title());
        assertEquals(MatchStatus.PARTIAL, enrichment.matchStatus());
        assertNull(enrichment.metadata().recordingMbid());
    }

    @Test
    void itunesOnlyAnswerGivesPartialMatch() {        when(providerManager.lookupMetadataFrom(eq("musicbrainz"), any(), any()))
                .thenThrow(ProviderException.noMatch("musicbrainz", "Provider 返回空结果"));
        when(providerManager.lookupMetadataFrom(eq("itunes"), any(), any()))
                .thenReturn(new MetadataLookup(itunesRecord("晴天", List.of("周杰倫"), 269_000), false));
        when(coverService.probe(any())).thenReturn(new CoverService.CoverProbe(true, "ITUNES", 500, null));

        CandidateEnrichment enrichment = service.enrich("local-user", TASK_ID, CANDIDATE_ID);

        assertEquals(MatchStatus.PARTIAL, enrichment.matchStatus());
        assertEquals(0.75, enrichment.confidence());
        assertEquals("ITUNES", enrichment.provenance().get("album"));
        // 标识符只认 MusicBrainz，iTunes 不提供就不能凭空填
        assertNull(enrichment.metadata().recordingMbid());
    }

    @Test
    void coverProbeSuccessReturnsBackendRelativeUrl() {
        when(providerManager.lookupMetadataFrom(eq("musicbrainz"), any(), any()))
                .thenReturn(new MetadataLookup(record("mb-1", "晴天", List.of("周杰倫"), ISRC, 269_000), false));
        when(providerManager.lookupMetadataFrom(eq("itunes"), any(), any()))
                .thenReturn(new MetadataLookup(itunesRecord("晴天", List.of("周杰倫"), 269_000), false));
        when(coverService.probe(any())).thenReturn(new CoverService.CoverProbe(true, "ITUNES", 500, null));

        CandidateEnrichment enrichment = service.enrich("local-user", TASK_ID, CANDIDATE_ID);

        assertEquals(true, enrichment.cover().available());
        assertEquals("/api/v1/recognitions/" + TASK_ID + "/candidates/" + CANDIDATE_ID + "/cover?size=500",
                enrichment.cover().url());
        assertTrue(enrichment.cover().url().startsWith("/api/v1/"));
        assertEquals(500, enrichment.cover().size());
        assertEquals("ITUNES", enrichment.cover().source());
        assertNull(enrichment.cover().reason());
    }

    @Test
    void coverProbeFailureKeepsSourceAndReason() {
        when(providerManager.lookupMetadataFrom(eq("musicbrainz"), any(), any()))
                .thenReturn(new MetadataLookup(record("mb-1", "晴天", List.of("周杰倫"), ISRC, 269_000), false));
        when(providerManager.lookupMetadataFrom(eq("itunes"), any(), any()))
                .thenThrow(ProviderException.noMatch("itunes", "Provider 返回空结果"));
        when(coverService.probe(any())).thenReturn(new CoverService.CoverProbe(false, "ITUNES", 500,
                "COVER_UPSTREAM_UNREACHABLE"));

        CandidateEnrichment enrichment = service.enrich("local-user", TASK_ID, CANDIDATE_ID);

        assertFalse(enrichment.cover().available());
        assertNull(enrichment.cover().url());
        assertEquals("ITUNES", enrichment.cover().source());
        assertEquals("COVER_UPSTREAM_UNREACHABLE", enrichment.cover().reason());
    }

    @Test
    void cachedFlagComesFromProviderLookup() {
        when(providerManager.lookupMetadataFrom(eq("musicbrainz"), any(), any()))
                .thenReturn(new MetadataLookup(record("mb-1", "晴天", List.of("周杰倫"), ISRC, 269_000), true));
        when(providerManager.lookupMetadataFrom(eq("itunes"), any(), any()))
                .thenReturn(new MetadataLookup(itunesRecord("晴天", List.of("周杰倫"), 269_000), false));
        when(coverService.probe(any())).thenReturn(new CoverService.CoverProbe(true, "ITUNES", 500, null));

        CandidateEnrichment enrichment = service.enrich("local-user", TASK_ID, CANDIDATE_ID);

        assertTrue(enrichment.cached());
        assertEquals(NOW, enrichment.generatedAt());
    }

    /** 一次失败后的 30 秒内重复请求直接 429，且不再触发上游调用 */
    @Test
    void repeatedRequestAfterFailureIsThrottled() {
        when(providerManager.lookupMetadataFrom(eq("musicbrainz"), any(), any()))
                .thenThrow(ProviderException.temporary("musicbrainz", "调用超时: 8000ms", null));
        when(providerManager.lookupMetadataFrom(eq("itunes"), any(), any()))
                .thenThrow(ProviderException.temporary("itunes", "调用超时: 8000ms", null));

        assertThrows(RecognitionApiException.class,
                () -> service.enrich("local-user", TASK_ID, CANDIDATE_ID));

        RecognitionApiException throttled = assertThrows(RecognitionApiException.class,
                () -> service.enrich("local-user", TASK_ID, CANDIDATE_ID));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, throttled.status());
        assertEquals("RATE_LIMITED", throttled.code());
        verify(providerManager, times(1)).lookupMetadataFrom(eq("musicbrainz"), any(), any());
    }

    /** 节流窗口过期后恢复正常 */
    @Test
    void throttleWindowExpiresAfterThirtySeconds() {
        when(providerManager.lookupMetadataFrom(eq("musicbrainz"), any(), any()))
                .thenThrow(ProviderException.noMatch("musicbrainz", "Provider 返回空结果"))
                .thenReturn(new MetadataLookup(record("mb-1", "晴天", List.of("周杰倫"), ISRC, 269_000), false));
        when(providerManager.lookupMetadataFrom(eq("itunes"), any(), any()))
                .thenThrow(ProviderException.temporary("itunes", "调用超时: 8000ms", null))
                .thenReturn(new MetadataLookup(itunesRecord("晴天", List.of("周杰倫"), 269_000), false));
        when(coverService.probe(any())).thenReturn(new CoverService.CoverProbe(true, "ITUNES", 500, null));

        assertThrows(RecognitionApiException.class,
                () -> service.enrich("local-user", TASK_ID, CANDIDATE_ID));

        clock.advance(Duration.ofSeconds(31));
        CandidateEnrichment enrichment = service.enrich("local-user", TASK_ID, CANDIDATE_ID);

        assertEquals(MatchStatus.MATCHED, enrichment.matchStatus());
    }

    private RecognitionTaskRecord task() {
        return new RecognitionTaskRecord(TASK_ID, "local-user", RecognitionInputType.AUDIO_FINGERPRINT,
                null, null, "f".repeat(64), "dedupe", null, RecognitionTaskStatus.SUCCEEDED,
                "audd", 1, null, null, 1, 0, "trace", NOW, NOW, NOW, NOW.plusSeconds(86_400));
    }

    private RecognitionCandidateRecord candidate() {
        return new RecognitionCandidateRecord(CANDIDATE_ID, TASK_ID, 0, "晴天", List.of("周杰倫"),
                null, 269_000, null, new BigDecimal("0.920"),
                Map.of("ISRC", ISRC), null, NOW);
    }

    private RecognitionCandidateRecord candidateWithoutIds() {
        return new RecognitionCandidateRecord(CANDIDATE_ID, TASK_ID, 0, "晴天", List.of("周杰倫"),
                null, 269_000, null, new BigDecimal("0.920"), Map.of(), null, NOW);
    }

    private MetadataRecord record(String mbid, String title, List<String> artists, String isrc, int durationMs) {
        RecordingDTO recording = new RecordingDTO(mbid, title, artists,
                isrc == null ? Map.of() : Map.of("ISRC", isrc), Duration.ofMillis(durationMs),
                LocalDate.of(2003, 7, 31), VersionType.ORIGINAL, null);
        ReleaseDTO release = new ReleaseDTO("release-" + mbid, "葉惠美", LocalDate.of(2003, 7, 31),
                "TW", "Official", "CD");
        return new MetadataRecord(null, recording, List.of(release), List.of(),
                List.of("https://coverartarchive.org/release/release-" + mbid + "/front-500"),
                null, new SourceRef("musicbrainz", mbid, "CC0", NOW));
    }

    private MetadataRecord itunesRecord(String title, List<String> artists, int durationMs) {
        RecordingDTO recording = new RecordingDTO(null, title, artists, Map.of(),
                Duration.ofMillis(durationMs), LocalDate.of(2003, 7, 31), VersionType.ORIGINAL, null);
        ReleaseDTO release = new ReleaseDTO(null, "葉惠美", LocalDate.of(2003, 7, 31),
                "TW", null, null);
        return new MetadataRecord(null, recording, List.of(release), List.of(),
                List.of(ITUNES_COVER), null, new SourceRef("itunes", "12345", "APPLE_PROMO_CONTENT", NOW));
    }

    /** 可推进的时钟：同时驱动任务过期判断与失败节流窗口 */
    private static final class MutableClock extends Clock {

        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        private void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
