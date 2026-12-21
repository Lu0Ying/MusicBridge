package com.musicbridge.recognition;

import com.musicbridge.common.RequestContext;
import com.musicbridge.media.CoverService;
import com.musicbridge.metadata.enrich.CandidateEnrichment;
import com.musicbridge.metadata.enrich.CoverDescriptor;
import com.musicbridge.metadata.fusion.CandidateMetadata;
import com.musicbridge.metadata.fusion.FusionResult;
import com.musicbridge.metadata.fusion.MatchStatus;
import com.musicbridge.metadata.fusion.MetadataFusionService;
import com.musicbridge.provider.dto.MetadataRecord;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.manager.MetadataLookup;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.metadata.MetadataQuery;
import org.springframework.stereotype.Service;

import java.time.Clock;

/**
 * 候选补全编排：校验 → 双源取数 → 融合 → 封面可达性探测。
 * <p>不写任何数据库表（music_resource 需要 recording_id，未确认候选没有该行，本批不为此造正式记录）。
 * 单候选最多 2 次外部请求（MusicBrainz + iTunes），符合契约 §6.3 的 3 次上限。</p>
 */
@Service
public class CandidateEnrichService {

    static final String MUSICBRAINZ_ID = "musicbrainz";
    static final String ITUNES_ID = "itunes";
    private static final int COVER_SIZE = 500;
    private static final int MAX_EXTERNAL_CALLS = 3;
    private static final int MAX_SWITCHES = 1;

    private final CandidateAccessService accessService;
    private final ProviderManager providerManager;
    private final MetadataFusionService fusionService;
    private final CoverService coverService;
    private final EnrichRateGuard rateGuard;
    private final Clock clock;

    public CandidateEnrichService(CandidateAccessService accessService,
                                  ProviderManager providerManager,
                                  MetadataFusionService fusionService,
                                  CoverService coverService,
                                  EnrichRateGuard rateGuard,
                                  Clock clock) {
        this.accessService = accessService;
        this.providerManager = providerManager;
        this.fusionService = fusionService;
        this.coverService = coverService;
        this.rateGuard = rateGuard;
        this.clock = clock;
    }

    public CandidateEnrichment enrich(String userId, String recognitionId, String candidateId) {
        CandidateContext context = accessService.require(userId, recognitionId, candidateId);
        RecognitionCandidateRecord candidate = context.candidate();

        if (!providerManager.hasAvailableMetadataProvider()) {
            throw RecognitionApiException.metadataUnavailable();
        }
        rateGuard.requireNotThrottled(candidateId);

        CandidateMetadata base = toCandidateMetadata(candidate);
        LookupOutcome outcome = lookup(base, providerContext(context, userId));

        // 两家都答"没有这首"属于权威答复，交给融合层给出 UNMATCHED；只有真失败才 503
        if (outcome.absent() && outcome.failure() != null) {
            rateGuard.recordFailure(candidateId);
            throw RecognitionApiException.metadataUnavailable();
        }

        FusionResult fusion = fusionService.fuse(base, outcome.brainz(), outcome.apple());

        // 有来源没答上来时不能声称"确认不是同一首"：UNMATCHED 只在所有来源都给了权威答复时才成立
        if (fusion.matchStatus() == MatchStatus.UNMATCHED && outcome.failure() != null) {
            rateGuard.recordFailure(candidateId);
            throw RecognitionApiException.metadataUnavailable();
        }

        return new CandidateEnrichment(recognitionId, candidateId, fusion.matchStatus(), fusion.confidence(),
                fusion.metadata(), fusion.provenance(), fusion.conflicts(),
                coverDescriptor(fusion, recognitionId, candidateId), outcome.cached(), clock.instant());
    }

    /**
     * 封面二进制：复用同一条"校验 → 取数 → 融合"路径，不另建选路逻辑。
     * <p>先校验尺寸再发外部请求，避免用非法参数触发上游调用；
     * 来源全部失败时按 502 处理，而不是谎称"没有封面"。</p>
     */
    public CoverService.CoverImage loadCover(String userId, String recognitionId, String candidateId,
                                             Integer requestedSize) {
        CandidateContext context = accessService.require(userId, recognitionId, candidateId);
        int size = coverService.normalizeSize(requestedSize);
        CandidateMetadata base = toCandidateMetadata(context.candidate());
        LookupOutcome outcome = lookup(base, providerContext(context, userId));
        if (outcome.absent() && outcome.failure() != null) {
            throw RecognitionApiException.coverUpstreamFailed("封面来源暂不可用");
        }
        FusionResult fusion = fusionService.fuse(base, outcome.brainz(), outcome.apple());
        return coverService.load(fusion.covers(), size);
    }

    private RequestContext providerContext(CandidateContext context, String userId) {
        return RequestContext.withTask(context.task().id(), userId, MAX_EXTERNAL_CALLS, MAX_SWITCHES);
    }

    /**
     * 向 MusicBrainz 与 iTunes 各取一次，同时记录"是否命中缓存"与"是否真失败"。
     * <p>ProviderManager 以 {@code NO_MATCH} 异常表达"上游明确没有"，那不算失败。</p>
     */
    private LookupOutcome lookup(CandidateMetadata base, RequestContext providerContext) {
        ProviderException failure = null;
        MetadataLookup brainz = null;
        MetadataLookup apple = null;
        try {
            brainz = providerManager.lookupMetadataFrom(MUSICBRAINZ_ID, metadataQuery(base), providerContext);
        } catch (ProviderException e) {
            failure = answerFailure(e);
        }
        try {
            apple = providerManager.lookupMetadataFrom(ITUNES_ID,
                    MetadataQuery.byTitle(base.title(), base.artists(), null), providerContext);
        } catch (ProviderException e) {
            if (failure == null) {
                failure = answerFailure(e);
            }
        }
        return new LookupOutcome(
                brainz == null ? null : brainz.record(),
                apple == null ? null : apple.record(),
                brainz != null && brainz.cached(),
                apple != null && apple.cached(),
                failure);
    }

    /**
     * 区分"上游明确答复没有"与"没问到"。
     * <p>{@code NO_MATCH}/{@code UNSUPPORTED_INPUT} 是自身的业务答复：源可用、确实没这首，
     * 契约要求这种情况返回 200 + UNMATCHED。只有超时、限流、5xx、配置错误等才算失败，
     * 此时不能声称"确认不是同一首"。</p>
     */
    private ProviderException answerFailure(ProviderException exception) {
        return switch (exception.errorCode()) {
            case NO_MATCH, UNSUPPORTED_INPUT -> null;
            default -> exception;
        };
    }

    /** 有标识符优先用标识符直查；否则退回标题 + 艺人检索（匹配判定在融合层） */
    private MetadataQuery metadataQuery(CandidateMetadata base) {
        String mbid = base.externalId("MBID");
        if (mbid != null && !mbid.isBlank()) {
            return MetadataQuery.byRecordingMbid(mbid);
        }
        if (base.isrc() != null && !base.isrc().isBlank()) {
            return MetadataQuery.byIsrc(base.isrc());
        }
        return MetadataQuery.byTitle(base.title(), base.artists(), null);
    }

    private CandidateMetadata toCandidateMetadata(RecognitionCandidateRecord candidate) {
        return new CandidateMetadata(candidate.title(), candidate.artists(), candidate.album(),
                candidate.durationMs(), candidate.candidateReleaseHint(), candidate.externalIds());
    }

    private CoverDescriptor coverDescriptor(FusionResult fusion, String recognitionId, String candidateId) {
        CoverService.CoverProbe probe = coverService.probe(fusion.covers());
        if (!probe.available()) {
            return new CoverDescriptor(false, null, probe.size(), probe.source(), probe.reason());
        }
        String url = "/api/v1/recognitions/" + recognitionId + "/candidates/" + candidateId
                + "/cover?size=" + COVER_SIZE;
        return new CoverDescriptor(true, url, COVER_SIZE, probe.source(), null);
    }

    /** 一次双源取数的结果：空值表示该源没有给出记录（可能是"没有"也可能是"失败"，由 failure 区分） */
    private record LookupOutcome(MetadataRecord brainz,
                                 MetadataRecord apple,
                                 boolean brainzCached,
                                 boolean appleCached,
                                 ProviderException failure) {

        boolean absent() {
            return brainz == null && apple == null;
        }

        boolean cached() {
            return brainzCached || appleCached;
        }
    }
}
