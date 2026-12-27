package com.musicbridge.provider.audd;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.common.RequestContext;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.recognition.RecognitionCandidate;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.provider.recognition.RecognitionRequest;
import com.musicbridge.provider.recognition.RecognitionResult;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AudD 适配器单元测试：全部使用可注入的假 HTTP 响应，绝不访问真实网络或真实 AudD。
 */
class AuddRecognitionProviderTest {

    private static final String FAKE_TOKEN = "test-token-not-real";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-09T00:00:00Z"), ZoneOffset.UTC);
    private static final RequestContext CTX = RequestContext.withBudget("user-1", 5, 2);

    private final AtomicInteger uploads = new AtomicInteger();

    @Test
    void parsesSuccessfulResponseIntoCanonicalCandidate() {
        AuddRecognitionProvider provider = provider(tokenSetting(FAKE_TOKEN), response(200, """
                {"status":"success","result":{
                  "artist":"周杰伦","title":"晴天","album":"叶惠美","release_date":"2003-07-31",
                  "apple_music":{"id":"1440806041"},"spotify":{"id":"spotify-abc"}}}
                """), 10_000);

        RecognitionResult result = provider.recognize(rawRequest(Duration.ofSeconds(10)), CTX);

        assertTrue(result.hasMatch());
        assertEquals(AuddRecognitionProvider.PROVIDER_ID, result.providerId());
        RecognitionCandidate candidate = result.candidates().get(0);
        assertEquals("晴天", candidate.title());
        assertEquals(java.util.List.of("周杰伦"), candidate.artists());
        assertEquals("叶惠美", candidate.album());
        assertEquals(LocalDate.of(2003, 7, 31), candidate.candidateReleaseHint());
        assertEquals("1440806041", candidate.externalIds().get("ITUNES_ID"));
        assertEquals("spotify-abc", candidate.externalIds().get("SPOTIFY_ID"));
        assertNull(candidate.duration(), "响应未提供时长时必须为 null，不得估算");
        assertNull(candidate.confidence(), "响应未提供置信度时必须为 null，不得编造");
        assertNull(candidate.debugReference(), "第三方链接不得进入受控调试引用");
        assertEquals(1, uploads.get());
    }

    @Test
    void mapsNullResultToEmptyRecognitionResult() {
        AuddRecognitionProvider provider = provider(tokenSetting(FAKE_TOKEN),
                response(200, "{\"status\":\"success\",\"result\":null}"), 10_000);

        RecognitionResult result = provider.recognize(rawRequest(Duration.ofSeconds(5)), CTX);

        assertFalse(result.hasMatch(), "200 且 result=null 是正常无匹配，不是错误");
        assertEquals(0, result.candidates().size());
    }

    @Test
    void treatsBlankTitleAsNoMatch() {
        AuddRecognitionProvider provider = provider(tokenSetting(FAKE_TOKEN),
                response(200, "{\"status\":\"success\",\"result\":{\"title\":\"  \",\"artist\":\"x\"}}"), 10_000);

        RecognitionResult result = provider.recognize(rawRequest(Duration.ofSeconds(5)), CTX);

        assertFalse(result.hasMatch());
    }

    @Test
    void mapsUnauthorizedToAuthInvalid() {
        AuddRecognitionProvider provider = provider(tokenSetting(FAKE_TOKEN), response(401, "{}"), 10_000);

        ProviderException error = assertThrows(ProviderException.class,
                () -> provider.recognize(rawRequest(Duration.ofSeconds(5)), CTX));

        assertEquals(ProviderErrorCode.AUTH_INVALID, error.errorCode());
        assertEquals(401, error.httpStatus());
    }

    @Test
    void mapsTooManyRequestsToRateLimitedWithRetryAfter() {
        AuddRecognitionProvider provider = provider(tokenSetting(FAKE_TOKEN),
                new AuddApiResponse(429, "{}", Duration.ofSeconds(5)), 10_000);

        ProviderException error = assertThrows(ProviderException.class,
                () -> provider.recognize(rawRequest(Duration.ofSeconds(5)), CTX));

        assertEquals(ProviderErrorCode.RATE_LIMITED, error.errorCode());
        assertEquals(Duration.ofSeconds(5), error.retryAfter());
        assertEquals(429, error.httpStatus());
    }

    @Test
    void mapsHttp5xxToNonRetryableUpstreamError() {
        AuddRecognitionProvider provider = provider(tokenSetting(FAKE_TOKEN), response(503, "{}"), 10_000);

        ProviderException error = assertThrows(ProviderException.class,
                () -> provider.recognize(rawRequest(Duration.ofSeconds(5)), CTX));

        assertEquals(ProviderErrorCode.UPSTREAM_ERROR, error.errorCode());
        assertEquals(503, error.httpStatus());
        assertEquals("HTTP_503", error.providerErrorCode());
        assertTrue(error.getMessage().contains("不自动重试"));
    }

    @Test
    void mapsMalformedBodyToUpstreamError() {
        AuddRecognitionProvider provider = provider(tokenSetting(FAKE_TOKEN), response(200, "<html>oops</html>"), 10_000);

        ProviderException error = assertThrows(ProviderException.class,
                () -> provider.recognize(rawRequest(Duration.ofSeconds(5)), CTX));

        assertEquals(ProviderErrorCode.UPSTREAM_ERROR, error.errorCode());
    }

    @Test
    void mapsOfficialError901ToAuthInvalidAndKeepsProviderCode() {
        AuddRecognitionProvider provider = provider(tokenSetting(FAKE_TOKEN),
                response(200, "{\"status\":\"error\",\"error\":{\"error_code\":901,\"error_message\":\"x\"}}"),
                10_000);

        ProviderException error = assertThrows(ProviderException.class,
                () -> provider.recognize(rawRequest(Duration.ofSeconds(5)), CTX));

        assertEquals(ProviderErrorCode.AUTH_INVALID, error.errorCode());
        assertEquals("901", error.providerErrorCode(), "官方错误码必须原样保留，便于排查");
        assertTrue(error.getMessage().contains("901"));
    }

    @Test
    void mapsTransportFailureToTemporaryUnavailable() {
        AuddRecognitionProvider provider = providerWithClient(tokenSetting(FAKE_TOKEN), (token, name, type, bytes) -> {
            throw new IllegalStateException("connection reset");
        }, 10_000);

        ProviderException error = assertThrows(ProviderException.class,
                () -> provider.recognize(rawRequest(Duration.ofSeconds(5)), CTX));

        assertEquals(ProviderErrorCode.TEMPORARY_UNAVAILABLE, error.errorCode());
    }

    @Test
    void declaresRawAudioOnlyCapability() {
        AuddRecognitionProvider provider = provider(tokenSetting(FAKE_TOKEN), response(200, "{}"), 10_000);

        assertEquals(Set.of(RecognitionInputType.RAW_AUDIO), provider.capabilities().inputTypes());
        assertTrue(provider.supports(RecognitionInputType.RAW_AUDIO));
        assertFalse(provider.supports(RecognitionInputType.AUDIO_FINGERPRINT),
                "AudD 不接受 Chromaprint 指纹，必须声明不支持");
        assertFalse(provider.capabilities().returnsIsrc());
        assertFalse(provider.capabilities().supportsLanguageHint());
        assertEquals(12, provider.maxAudioDurationSeconds());
    }

    @Test
    void rejectsFingerprintRequestWithoutCallingHttp() {
        AuddRecognitionProvider provider = provider(tokenSetting(FAKE_TOKEN), response(200, "{}"), 10_000);
        RecognitionRequest fingerprint = new RecognitionRequest(RecognitionInputType.AUDIO_FINGERPRINT,
                null, "fp-1", Duration.ofSeconds(10), null, "zh");

        ProviderException error = assertThrows(ProviderException.class,
                () -> provider.recognize(fingerprint, CTX));

        assertEquals(ProviderErrorCode.UNSUPPORTED_INPUT, error.errorCode());
        assertEquals(0, uploads.get(), "不支持的类型不得发起 HTTP 调用");
    }

    @Test
    void rejectsClipLongerThanTwelveSecondsExplicitly() {
        AuddRecognitionProvider provider = provider(tokenSetting(FAKE_TOKEN), response(200, "{}"), 13_000);

        ProviderException error = assertThrows(ProviderException.class,
                () -> provider.recognize(rawRequest(null), CTX));

        assertEquals(ProviderErrorCode.UNSUPPORTED_INPUT, error.errorCode());
        assertEquals(0, uploads.get(), "超长片段必须显式拒绝，不得静默截断后上传");
    }

    @Test
    void acceptsClipExactlyTwelveSeconds() {
        AuddRecognitionProvider provider = provider(tokenSetting(FAKE_TOKEN),
                response(200, "{\"status\":\"success\",\"result\":null}"), 12_000);

        provider.recognize(rawRequest(null), CTX);

        assertEquals(1, uploads.get());
    }

    @Test
    void missingTokenFailsConfigCheckAndRejectsCall() {
        AuddRecognitionProvider provider = provider(tokenSetting(""), response(200, "{}"), 10_000);

        assertFalse(provider.checkConfig().ready());
        assertTrue(provider.checkConfig().missingItems().contains("api-key"));

        ProviderException error = assertThrows(ProviderException.class,
                () -> provider.recognize(rawRequest(null), CTX));

        assertEquals(ProviderErrorCode.CONFIG_ERROR, error.errorCode());
        assertEquals(0, uploads.get(), "未配置 Token 不得发起任何外部调用");
    }

    @Test
    void missingClipIsRejectedWithoutHttpCall() {
        ProviderProperties properties = properties(tokenSetting(FAKE_TOKEN));
        AuddRecognitionProvider provider = new AuddRecognitionProvider(properties,
                (token, name, type, bytes) -> {
                    uploads.incrementAndGet();
                    return new AuddApiResponse(200, "{}", null);
                },
                (userId, clipId) -> Optional.empty(), new ObjectMapper(), CLOCK);

        ProviderException error = assertThrows(ProviderException.class,
                () -> provider.recognize(rawRequest(null), CTX));

        assertEquals(ProviderErrorCode.UNSUPPORTED_INPUT, error.errorCode());
        assertEquals(0, uploads.get());
    }

    @Test
    void mapsOfficialHttp200ErrorCodesToExactCategories() {
        java.util.Map<String, ProviderErrorCode> expected = java.util.Map.ofEntries(
                java.util.Map.entry("900", ProviderErrorCode.AUTH_INVALID),
                java.util.Map.entry("901", ProviderErrorCode.AUTH_INVALID),
                java.util.Map.entry("903", ProviderErrorCode.AUTH_INVALID),
                java.util.Map.entry("902", ProviderErrorCode.QUOTA_EXCEEDED),
                java.util.Map.entry("904", ProviderErrorCode.UPSTREAM_ERROR),
                java.util.Map.entry("905", ProviderErrorCode.UPSTREAM_ERROR),
                java.util.Map.entry("600", ProviderErrorCode.UPSTREAM_ERROR),
                java.util.Map.entry("601", ProviderErrorCode.UPSTREAM_ERROR),
                java.util.Map.entry("602", ProviderErrorCode.UPSTREAM_ERROR),
                java.util.Map.entry("700", ProviderErrorCode.UPSTREAM_ERROR),
                java.util.Map.entry("701", ProviderErrorCode.UPSTREAM_ERROR),
                java.util.Map.entry("702", ProviderErrorCode.UPSTREAM_ERROR),
                java.util.Map.entry("300", ProviderErrorCode.UNSUPPORTED_INPUT),
                java.util.Map.entry("400", ProviderErrorCode.UNSUPPORTED_INPUT),
                java.util.Map.entry("500", ProviderErrorCode.UNSUPPORTED_INPUT),
                java.util.Map.entry("610", ProviderErrorCode.UPSTREAM_ERROR),
                java.util.Map.entry("611", ProviderErrorCode.UPSTREAM_ERROR),
                java.util.Map.entry("19", ProviderErrorCode.TEMPORARY_UNAVAILABLE),
                java.util.Map.entry("100", ProviderErrorCode.UPSTREAM_ERROR),
                java.util.Map.entry("1000", ProviderErrorCode.UPSTREAM_ERROR),
                java.util.Map.entry("99999", ProviderErrorCode.UPSTREAM_ERROR));

        for (java.util.Map.Entry<String, ProviderErrorCode> entry : expected.entrySet()) {
            String code = entry.getKey();
            AuddRecognitionProvider provider = provider(tokenSetting(FAKE_TOKEN),
                    response(200, "{\"status\":\"error\",\"error\":{\"error_code\":" + code
                            + ",\"error_message\":\"reason for " + code + "\"}}"),
                    10_000);
            ProviderException error = assertThrows(ProviderException.class,
                    () -> provider.recognize(rawRequest(Duration.ofSeconds(5)), CTX), "code=" + code);
            assertEquals(entry.getValue(), error.errorCode(), "code=" + code);
            assertEquals(code, error.providerErrorCode(), "code=" + code);
            assertTrue(error.getMessage().contains(code), "code=" + code);
        }
    }

    @Test
    void sanitizesProviderErrorMessageWithoutLeakingLongTokens() {
        String longLikeToken = "abc123XYZ_-9876543210abcdef1234567890";
        AuddRecognitionProvider provider = provider(tokenSetting(FAKE_TOKEN),
                response(200, "{\"status\":\"error\",\"error\":{\"error_code\":900,\"error_message\":\"bad "
                        + longLikeToken + "\"}}"),
                10_000);

        ProviderException error = assertThrows(ProviderException.class,
                () -> provider.recognize(rawRequest(Duration.ofSeconds(5)), CTX));

        assertFalse(error.getMessage().contains(longLikeToken));
        assertTrue(error.getMessage().contains("[已脱敏]"));
        assertEquals("900", error.providerErrorCode());
    }

    @Test
    void acceptsSuccessWithOptionalFieldsMissingAndKeepsNoMatchSemantics() {
        AuddRecognitionProvider minimal = provider(tokenSetting(FAKE_TOKEN),
                response(200, "{\"status\":\"success\",\"result\":{\"artist\":\"A\",\"title\":\"T\"}}"), 10_000);
        RecognitionResult result = minimal.recognize(rawRequest(Duration.ofSeconds(5)), CTX);
        assertEquals(1, result.candidates().size());
        assertEquals("T", result.candidates().get(0).title());
        assertEquals(java.util.List.of("A"), result.candidates().get(0).artists());
        assertNull(result.candidates().get(0).duration());
        assertNull(result.candidates().get(0).candidateReleaseHint());
        assertTrue(result.candidates().get(0).externalIds().isEmpty());

        AuddRecognitionProvider noMatch = provider(tokenSetting(FAKE_TOKEN),
                response(200, "{\"status\":\"success\",\"result\":null}"), 10_000);
        assertTrue(noMatch.recognize(rawRequest(Duration.ofSeconds(5)), CTX).candidates().isEmpty(),
                "success + result:null 是正常的无匹配，不是异常");
    }

    // ---------------------------------------------------------------- 测试辅助

    private AuddRecognitionProvider provider(ProviderProperties.ProviderSetting setting,
                                             AuddApiResponse response, long clipDurationMs) {
        return providerWithClient(setting, (token, name, type, bytes) -> {
            uploads.incrementAndGet();
            return response;
        }, clipDurationMs);
    }

    private AuddRecognitionProvider providerWithClient(ProviderProperties.ProviderSetting setting,
                                                       AuddApiClient client, long clipDurationMs) {
        ProviderProperties properties = properties(setting);
        AuddClipAudioSource audioSource = (userId, clipId) -> Optional.of(
                new AuddAudioClip(new byte[]{1, 2, 3}, "clip.mp3", "audio/mpeg", clipDurationMs));
        return new AuddRecognitionProvider(properties, client, audioSource, new ObjectMapper(), CLOCK);
    }

    private ProviderProperties properties(ProviderProperties.ProviderSetting setting) {
        ProviderProperties properties = new ProviderProperties();
        properties.getEntries().put(AuddRecognitionProvider.PROVIDER_ID, setting);
        return properties;
    }

    private static ProviderProperties.ProviderSetting tokenSetting(String token) {
        ProviderProperties.ProviderSetting setting = new ProviderProperties.ProviderSetting();
        setting.setEnabled(true);
        setting.setApiKey(token);
        return setting;
    }

    private static AuddApiResponse response(int status, String body) {
        return new AuddApiResponse(status, body, null);
    }

    private static RecognitionRequest rawRequest(Duration duration) {
        return new RecognitionRequest(RecognitionInputType.RAW_AUDIO, "clip-1", null, duration, "consent-1", "zh");
    }
}
