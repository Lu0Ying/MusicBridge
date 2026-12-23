package com.musicbridge.preview;

import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.preview.PreviewDescriptor;
import com.musicbridge.provider.preview.PreviewUnavailableReason;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.recognition.CandidateAccessService;
import com.musicbridge.recognition.CandidateContext;
import com.musicbridge.recognition.RecognitionApiException;
import com.musicbridge.recognition.RecognitionCandidateRecord;
import com.musicbridge.recognition.RecognitionTaskRecord;
import com.musicbridge.recognition.RecognitionTaskStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 试听能力判定：合规开关、引用复用与过期、reason 映射、GET 探测（HEAD 不算）。
 */
class PreviewServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-21T00:00:00Z");
    private static final String TASK_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String CANDIDATE_ID = "11111111-1111-4111-8111-111111111111";
    private static final String SOURCE_URL =
            "https://audio-ssl.itunes.apple.com/itunes-assets/preview.m4a";

    private CandidateAccessService accessService;
    private ProviderManager providerManager;
    private PreviewUpstreamClient upstreamClient;
    private PreviewProperties properties;
    private PreviewDescriptorStore store;
    private MutableClock clock;
    private PreviewService service;

    @BeforeEach
    void setUp() {
        accessService = mock(CandidateAccessService.class);
        providerManager = mock(ProviderManager.class);
        upstreamClient = mock(PreviewUpstreamClient.class);
        properties = new PreviewProperties();
        properties.setTermsVerified(true);
        clock = new MutableClock(NOW);
        store = new PreviewDescriptorStore(properties, clock);
        service = new PreviewService(accessService, providerManager, store,
                new PreviewCompliance(properties), upstreamClient, clock);

        when(accessService.require("local-user", TASK_ID, CANDIDATE_ID))
                .thenReturn(new CandidateContext(task("audd"), candidate()));
    }

    /** 合规开关未打开：不查上游、不缓存、不代理，但服务本身正常返回 */
    @Test
    void unverifiedTermsReturnUnavailableWithoutUpstreamCall() {
        properties.setTermsVerified(false);

        PreviewAvailability availability = service.describe("local-user", TASK_ID, CANDIDATE_ID);

        assertFalse(availability.available());
        assertEquals("TERMS_UNVERIFIED", availability.reason());
        assertEquals("TERMS_UNVERIFIED", availability.error().code());
        assertFalse(availability.error().retryable());
        assertTrue(availability.detail().contains("STORE_PAGE_LINK_MISSING"));
        assertTrue(availability.detail().contains("INDEPENDENT_ENTERTAINMENT_UNCONFIRMED"));
        assertFalse(availability.detail().contains("STORE_BADGE_NOT_IMPLEMENTED"));
        assertFalse(availability.detail().contains("COURTESY_NOTICE_NOT_IMPLEMENTED"));
        assertFalse(availability.downloadAllowed());
        assertEquals("STREAMING_PREVIEW_ONLY", availability.license());
        verifyNoInteractions(providerManager);
        verifyNoInteractions(upstreamClient);
    }

    @Test
    void availablePreviewReturnsBackendRelativeStreamUrl() {
        when(providerManager.describePreview(any(), any()))
                .thenReturn(PreviewDescriptor.available(SOURCE_URL, "TW", 30, "audio/mp4"));
        when(upstreamClient.probe(SOURCE_URL)).thenReturn(true);

        PreviewAvailability availability = service.describe("local-user", TASK_ID, CANDIDATE_ID);

        assertTrue(availability.available());
        assertEquals("ITUNES", availability.source());
        assertEquals("TW", availability.region());
        assertEquals(30, availability.durationSeconds());
        assertEquals("audio/mp4", availability.mimeType());
        assertEquals("STREAMING_PREVIEW_ONLY", availability.license());
        assertFalse(availability.downloadAllowed());
        assertNull(availability.reason());
        assertEquals(NOW.plus(Duration.ofMinutes(15)), availability.expiresAt());
        assertTrue(availability.streamUrl().startsWith("/api/v1/"));
        assertEquals("/api/v1/recognitions/" + TASK_ID + "/candidates/" + CANDIDATE_ID + "/preview/stream",
                availability.streamUrl());
        // 响应里不得出现任何第三方主机
        assertFalse(availability.streamUrl().contains("itunes.apple.com"));
    }

    @Test
    void storedReferenceIsReusedWithinTtl() {
        when(providerManager.describePreview(any(), any()))
                .thenReturn(PreviewDescriptor.available(SOURCE_URL, "TW", 30, "audio/mp4"));
        when(upstreamClient.probe(SOURCE_URL)).thenReturn(true);

        service.describe("local-user", TASK_ID, CANDIDATE_ID);
        service.describe("local-user", TASK_ID, CANDIDATE_ID);

        verify(providerManager, times(1)).describePreview(any(), any());
        verify(upstreamClient, times(1)).probe(SOURCE_URL);
    }

    @Test
    void expiredReferenceTriggersFreshLookup() {
        when(providerManager.describePreview(any(), any()))
                .thenReturn(PreviewDescriptor.available(SOURCE_URL, "TW", 30, "audio/mp4"));
        when(upstreamClient.probe(SOURCE_URL)).thenReturn(true);

        service.describe("local-user", TASK_ID, CANDIDATE_ID);
        clock.advance(Duration.ofMinutes(16));
        service.describe("local-user", TASK_ID, CANDIDATE_ID);

        verify(providerManager, times(2)).describePreview(any(), any());
    }

    /** 单地区无结果不代表歌曲不存在：实际命中地区必须回传 */
    @Test
    void hitRegionFromProviderIsReported() {
        when(providerManager.describePreview(any(), any()))
                .thenReturn(PreviewDescriptor.available(SOURCE_URL, "HK", 30, "audio/mp4"));
        when(upstreamClient.probe(SOURCE_URL)).thenReturn(true);

        PreviewAvailability availability = service.describe("local-user", TASK_ID, CANDIDATE_ID);

        assertEquals("HK", availability.region());
    }

    @Test
    void noPreviewIsNormalResult() {
        when(providerManager.describePreview(any(), any()))
                .thenReturn(PreviewDescriptor.unavailable(PreviewUnavailableReason.REGION_NOT_SUPPORTED,
                        "TW/HK/US 均无结果"));

        PreviewAvailability availability = service.describe("local-user", TASK_ID, CANDIDATE_ID);

        assertFalse(availability.available());
        assertEquals("REGION_NOT_SUPPORTED", availability.reason());
        assertNull(availability.streamUrl());
        assertEquals("STREAMING_PREVIEW_ONLY", availability.license());
    }

    @Test
    void rateLimitedUpstreamMapsToUpstreamLimitedWithRetryAfter() {
        when(providerManager.describePreview(any(), any()))
                .thenThrow(ProviderException.rateLimited("itunes", "限流", Duration.ofSeconds(12)));

        PreviewAvailability availability = service.describe("local-user", TASK_ID, CANDIDATE_ID);

        assertFalse(availability.available());
        assertEquals("UPSTREAM_LIMITED", availability.reason());
        assertEquals(12, availability.retryAfterSeconds());
    }

    @Test
    void timeoutMapsToProviderUnreachable() {
        when(providerManager.describePreview(any(), any()))
                .thenThrow(ProviderException.temporary("itunes", "调用超时: 8000ms", null));

        PreviewAvailability availability = service.describe("local-user", TASK_ID, CANDIDATE_ID);

        assertFalse(availability.available());
        assertEquals("PROVIDER_UNREACHABLE", availability.reason());
    }

    /** 直链 GET 探测失败（例如 HEAD 200 但 GET 拿不到字节）时不得对外声明可用 */
    @Test
    void failedGetProbeMakesPreviewUnavailable() {
        when(providerManager.describePreview(any(), any()))
                .thenReturn(PreviewDescriptor.available(SOURCE_URL, "TW", 30, "audio/mp4"));
        when(upstreamClient.probe(SOURCE_URL)).thenReturn(false);

        PreviewAvailability availability = service.describe("local-user", TASK_ID, CANDIDATE_ID);

        assertFalse(availability.available());
        assertEquals("PROVIDER_UNREACHABLE", availability.reason());
        // 探测失败的直链不写入引用，避免 /preview/stream 去代理一个不可用的地址
        assertEquals(Optional.empty(), store.find(CANDIDATE_ID));
    }

    @Test
    void mockCandidateIsRejectedBeforeAnyUpstreamCall() {
        when(accessService.require("local-user", TASK_ID, CANDIDATE_ID))
                .thenThrow(RecognitionApiException.mockResultNotConfirmable());

        RecognitionApiException exception = assertThrows(RecognitionApiException.class,
                () -> service.describe("local-user", TASK_ID, CANDIDATE_ID));

        assertEquals(HttpStatus.FORBIDDEN, exception.status());
        assertEquals("MOCK_RESULT_NOT_CONFIRMABLE", exception.code());
        verifyNoInteractions(providerManager);
    }

    private RecognitionTaskRecord task(String providerId) {
        return new RecognitionTaskRecord(TASK_ID, "local-user", RecognitionInputType.AUDIO_FINGERPRINT,
                null, null, "f".repeat(64), "dedupe", null, RecognitionTaskStatus.SUCCEEDED,
                providerId, 1, null, null, 1, 0, "trace", NOW, NOW, NOW, NOW.plusSeconds(86_400));
    }

    private RecognitionCandidateRecord candidate() {
        return new RecognitionCandidateRecord(CANDIDATE_ID, TASK_ID, 0, "晴天", List.of("周杰倫"),
                "葉惠美", 269_000, null, new BigDecimal("0.920"),
                Map.of("ISRC", "TW-A12-03-00001"), null, NOW);
    }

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
