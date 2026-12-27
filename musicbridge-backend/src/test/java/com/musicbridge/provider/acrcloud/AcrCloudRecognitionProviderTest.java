package com.musicbridge.provider.acrcloud;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.admin.ProviderAdminService;
import com.musicbridge.provider.audd.AuddAudioClip;
import com.musicbridge.provider.circuit.CircuitBreakerRegistry;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.manager.ProviderCallExecutor;
import com.musicbridge.provider.manager.ProviderRuntimeState;
import com.musicbridge.provider.observability.InMemoryProviderCallLogRecorder;
import com.musicbridge.provider.observability.ProviderCallOutcome;
import com.musicbridge.provider.registry.ProviderRegistry;
import com.musicbridge.provider.recognition.RecognitionCandidate;
import com.musicbridge.provider.recognition.RecognitionResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.client.ResourceAccessException;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.CLOCK;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.FAKE_HOST;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.FAKE_KEY;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.FAKE_SECRET;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.defaultClipSource;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.enable;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.json;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.managerOf;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.rawRequest;
import static com.musicbridge.provider.acrcloud.AcrCloudTestSupport.taskContext;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ACRCloud 响应映射、错误分类、凭据配置与音频边界，全部使用虚构凭据与假客户端。
 */
class AcrCloudRecognitionProviderTest {

    private static final String SUCCESS_BODY = """
            {
              "status": {"msg": "Success", "version": "1.0", "code": 0},
              "metadata": {"music": [{
                "title": "晴天",
                "artists": [{"name": "周杰伦"}, {"name": "合作艺人"}],
                "album": {"name": "叶惠美"},
                "duration_ms": 269000,
                "release_date": "2003-07-31",
                "acrid": "f34aa641057cd7ff2874212799cbd828",
                "external_ids": {"isrc": ["TWA120300001"]},
                "score": 100
              }]}
            }
            """;

    private ProviderProperties properties;
    private ProviderRuntimeState runtimeState;
    private InMemoryProviderCallLogRecorder recorder;
    private ProviderCallExecutor callExecutor;
    private AcrCloudTestSupport.FakeAcrCloudClient client;
    private AcrCloudRecognitionProvider provider;
    private com.musicbridge.provider.manager.ProviderManager manager;

    @BeforeEach
    void setUp() {
        properties = new ProviderProperties();
        ProviderProperties.ProviderSetting setting = enable(properties,
                AcrCloudRecognitionProvider.PROVIDER_ID, 110, 0);
        setting.setApiKey(FAKE_KEY);
        setting.setAccessSecret(FAKE_SECRET);
        setting.setBaseUrl(FAKE_HOST);
        runtimeState = new ProviderRuntimeState();
        recorder = new InMemoryProviderCallLogRecorder();
        callExecutor = new ProviderCallExecutor();
        client = new AcrCloudTestSupport.FakeAcrCloudClient();
        provider = AcrCloudTestSupport.provider(properties, client, defaultClipSource());
        manager = managerOf(properties, runtimeState, recorder, callExecutor, List.of(provider));
    }

    @AfterEach
    void tearDown() {
        callExecutor.shutdown();
    }

    @Test
    void mapsFullSuccessResponseWithMultipleArtistsIsrcAcridAndVendorScore() {
        client.response = json(200, SUCCESS_BODY);

        RecognitionResult result = manager.recognize(rawRequest("clip-full"), taskContext("task-full"));

        assertEquals(AcrCloudRecognitionProvider.PROVIDER_ID, result.providerId());
        assertEquals(1, result.candidates().size());
        RecognitionCandidate candidate = result.candidates().get(0);
        assertEquals("晴天", candidate.title());
        assertEquals(List.of("周杰伦", "合作艺人"), candidate.artists());
        assertEquals("叶惠美", candidate.album());
        assertEquals(Duration.ofMillis(269000), candidate.duration());
        assertEquals(LocalDate.parse("2003-07-31"), candidate.candidateReleaseHint());
        assertEquals(1.0, candidate.confidence(), 0.0001);
        assertEquals("f34aa641057cd7ff2874212799cbd828", candidate.externalIds().get("ACRCLOUD_ACRID"));
        assertEquals("TWA120300001", candidate.externalIds().get("ISRC"));
        assertEquals(1, client.uploads.get());
        assertEquals(FAKE_KEY, client.lastAccessKey);
        assertEquals(FAKE_SECRET, client.lastAccessSecret);
        assertEquals(ProviderCallOutcome.SUCCESS,
                recorder.recent(10).get(0).outcome());
    }

    @Test
    void optionalFieldsMissingDoNotBreakRecognition() {
        client.response = json(200, """
                {"status":{"code":0,"msg":"Success"},"metadata":{"music":[{"title":"T"}]}}
                """);

        RecognitionResult result = manager.recognize(rawRequest("clip-minimal"), taskContext("task-minimal"));

        RecognitionCandidate candidate = result.candidates().get(0);
        assertEquals("T", candidate.title());
        assertEquals(List.of(), candidate.artists());
        assertNull(candidate.album());
        assertNull(candidate.duration());
        assertNull(candidate.candidateReleaseHint());
        assertNull(candidate.confidence());
        assertNotNull(candidate.externalIds());
        assertTrue(candidate.externalIds().isEmpty());
    }

    @Test
    void status1001AndEmptyMusicAreNoMatchWithoutInventedCandidates() {
        client.response = json(200, "{\"status\":{\"code\":1001,\"msg\":\"Success with no result(s)\"}}");
        ProviderException noMatch = assertThrows(ProviderException.class,
                () -> manager.recognize(rawRequest("clip-1001"), taskContext("task-1001")));
        assertEquals(ProviderErrorCode.NO_MATCH, noMatch.errorCode());
        assertEquals(ProviderCallOutcome.NO_MATCH, recorder.recent(1).get(0).outcome());

        client.response = json(200, "{\"status\":{\"code\":0,\"msg\":\"Success\"},\"metadata\":{\"music\":[]}}");
        ProviderException emptyMusic = assertThrows(ProviderException.class,
                () -> manager.recognize(rawRequest("clip-empty"), taskContext("task-empty")));
        assertEquals(ProviderErrorCode.NO_MATCH, emptyMusic.errorCode());
        assertEquals(2, client.uploads.get());
    }

    @Test
    void businessErrorCodesMapToExactCategoriesAndPreserveSanitizedCodes() {
        check("1011", ProviderErrorCode.AUTH_INVALID, true);
        enableAgain();
        check("3001", ProviderErrorCode.AUTH_INVALID, true);
        enableAgain();
        check("3003", ProviderErrorCode.QUOTA_EXCEEDED, false);
        check("3000", ProviderErrorCode.TEMPORARY_UNAVAILABLE, false);
        check("99999", ProviderErrorCode.UPSTREAM_ERROR, false);
    }

    @Test
    void httpErrorsAndTimeoutAreClassifiedWithoutRetry() {
        checkHttp(401, ProviderErrorCode.AUTH_INVALID, true);
        enableAgain();
        checkHttp(429, ProviderErrorCode.RATE_LIMITED, false);
        checkHttp(500, ProviderErrorCode.TEMPORARY_UNAVAILABLE, false);

        AcrCloudTestSupport.FakeAcrCloudClient timeoutClient =
                new AcrCloudTestSupport.FakeAcrCloudClient() {
                    @Override
                    public AcrCloudApiResponse upload(String accessKey, String accessSecret,
                                                      String fileName, String contentType, byte[] audio) {
                        uploads.incrementAndGet();
                        throw new ResourceAccessException("read timed out", new SocketTimeoutException("timeout"));
                    }
                };
        manager = managerOf(properties, runtimeState, recorder, callExecutor,
                List.of(AcrCloudTestSupport.provider(properties, timeoutClient, defaultClipSource())));
        ProviderException timeout = assertThrows(ProviderException.class,
                () -> manager.recognize(rawRequest("clip-timeout"), taskContext("task-timeout")));
        assertEquals(ProviderErrorCode.TEMPORARY_UNAVAILABLE, timeout.errorCode());
        assertEquals("TIMEOUT", timeout.providerErrorCode());
        assertEquals(1, timeoutClient.uploads.get(), "超时不得自动重复上传");
    }

    @Test
    void missingCredentialsDisableProviderAndNeverExposeSecretInStatusDto() {
        ProviderProperties incomplete = new ProviderProperties();
        enable(incomplete, AcrCloudRecognitionProvider.PROVIDER_ID, 110, 0);
        AcrCloudRecognitionProvider unconfigured = AcrCloudTestSupport.provider(incomplete, client, defaultClipSource());
        assertEquals(List.of("access-key", "access-secret", "host"), unconfigured.checkConfig().missingItems());
        assertFalse(unconfigured.checkConfig().ready());

        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("test");
        ProviderRegistry registry = new ProviderRegistry(List.of(unconfigured), incomplete, env);
        assertTrue(registry.enabledCandidates(com.musicbridge.provider.ProviderCapability.RECOGNITION).isEmpty());
        assertFalse(registry.find(AcrCloudRecognitionProvider.PROVIDER_ID).orElseThrow().checkConfig().ready());

        ProviderAdminService admin = new ProviderAdminService(registry, properties, runtimeState,
                new CircuitBreakerRegistry(properties, CLOCK), CLOCK);
        String json = assertDoesNotThrowJson(admin);
        assertFalse(json.contains(FAKE_SECRET), "状态 DTO 不得包含 Access Secret");
        assertFalse(json.contains(FAKE_KEY), "状态 DTO 不得包含 Access Key");
    }

    @Test
    void officialAudioLimitsRejectOversizedClips() {
        AcrCloudRecognitionProvider longClipProvider = AcrCloudTestSupport.provider(properties, client,
                (userId, clipId) -> Optional.of(new AuddAudioClip(new byte[160044], "clip.wav", "audio/wav", 13_000)));
        ProviderException tooLong = assertThrows(ProviderException.class,
                () -> longClipProvider.recognize(rawRequest("clip-long"), taskContext("task-long")));
        assertEquals(ProviderErrorCode.UNSUPPORTED_INPUT, tooLong.errorCode());

        AcrCloudRecognitionProvider bigClipProvider = AcrCloudTestSupport.provider(properties, client,
                (userId, clipId) -> Optional.of(new AuddAudioClip(
                        new byte[AcrCloudRecognitionProvider.MAX_AUDIO_BYTES], "clip.wav", "audio/wav", 10_000)));
        ProviderException tooBig = assertThrows(ProviderException.class,
                () -> bigClipProvider.recognize(rawRequest("clip-big"), taskContext("task-big")));
        assertEquals(ProviderErrorCode.UNSUPPORTED_INPUT, tooBig.errorCode());
        assertEquals(0, client.uploads.get());
    }

    private static String assertDoesNotThrowJson(ProviderAdminService admin) {
        try {
            return new ObjectMapper().writeValueAsString(admin.listProviders());
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private void enableAgain() {
        runtimeState.enableProvider(AcrCloudRecognitionProvider.PROVIDER_ID);
    }

    private void check(String code, ProviderErrorCode expected, boolean expectDisabled) {
        runtimeState.enableProvider(AcrCloudRecognitionProvider.PROVIDER_ID);
        int before = client.uploads.get();
        client.response = json(200, "{\"status\":{\"code\":" + code
                + ",\"msg\":\"reason " + code + " secret-abcdefghijklmnopqrstuvwx\"}}");
        ProviderException error = assertThrows(ProviderException.class,
                () -> manager.recognize(rawRequest("clip-" + code), taskContext("task-" + code)));
        assertEquals(expected, error.errorCode());
        assertEquals(code, error.providerErrorCode());
        assertFalse(error.getMessage().contains("secret-abcdefghijklmnopqrstuvwx"), "长串凭据样式应脱敏");
        assertEquals(expectDisabled, runtimeState.isDisabled(AcrCloudRecognitionProvider.PROVIDER_ID));
        assertEquals(1, client.uploads.get() - before, "业务错误不得重试");
    }

    private void checkHttp(int status, ProviderErrorCode expected, boolean expectDisabled) {
        runtimeState.enableProvider(AcrCloudRecognitionProvider.PROVIDER_ID);
        int before = client.uploads.get();
        client.response = json(status, "{}");
        ProviderException error = assertThrows(ProviderException.class,
                () -> manager.recognize(rawRequest("clip-http-" + status), taskContext("task-http-" + status)));
        assertEquals(expected, error.errorCode());
        assertEquals("HTTP_" + status, error.providerErrorCode());
        assertEquals(expectDisabled, runtimeState.isDisabled(AcrCloudRecognitionProvider.PROVIDER_ID));
        assertEquals(1, client.uploads.get() - before, "HTTP 错误不得自动重复上传");
    }
}
