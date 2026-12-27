package com.musicbridge.provider.acrcloud;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.common.RequestContext;
import com.musicbridge.config.CacheProperties;
import com.musicbridge.config.ProviderProperties;
import com.musicbridge.provider.MusicProvider;
import com.musicbridge.provider.audd.AuddAudioClip;
import com.musicbridge.provider.audd.AuddClipAudioSource;
import com.musicbridge.provider.cache.CacheTtlPolicy;
import com.musicbridge.provider.cache.CaffeineProviderQueryCache;
import com.musicbridge.provider.cache.SingleFlight;
import com.musicbridge.provider.circuit.CircuitBreakerRegistry;
import com.musicbridge.provider.manager.ProviderCallExecutor;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.manager.ProviderRuntimeState;
import com.musicbridge.provider.manager.Sleeper;
import com.musicbridge.provider.observability.DefaultCostEstimator;
import com.musicbridge.provider.observability.InMemoryProviderCallLogRecorder;
import com.musicbridge.provider.observability.ProviderUsageStats;
import com.musicbridge.provider.ratelimit.RateLimiterRegistry;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.provider.recognition.RecognitionRequest;
import com.musicbridge.provider.registry.ProviderRegistry;
import org.springframework.mock.env.MockEnvironment;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/** 仅用于 ACRCloud 自动化测试的假客户端与 ProviderManager 装配，不访问真实服务。 */
public final class AcrCloudTestSupport {

    public static final String FAKE_KEY = "fake-access-key-not-real";
    public static final String FAKE_SECRET = "fake-access-secret-not-real";
    public static final String FAKE_HOST = "identify-cn-north-1.acrcloud.cn";
    public static final String FAKE_AUDD_TOKEN = "fake-audd-token-not-real";
    public static final Clock CLOCK = Clock.systemUTC();

    private AcrCloudTestSupport() {
    }

    public static ProviderProperties.ProviderSetting enable(ProviderProperties properties,
                                                      String providerId, int priority, int maxRetries) {
        ProviderProperties.ProviderSetting setting = properties.getEntries()
                .computeIfAbsent(providerId, key -> new ProviderProperties.ProviderSetting());
        setting.setEnabled(true);
        setting.setPriority(priority);
        setting.setMaxRetries(maxRetries);
        setting.setRequestsPerSecond(1000);
        setting.setBurstCapacity(1000);
        setting.setTimeoutMs(2000);
        return setting;
    }

    public static ProviderManager managerOf(ProviderProperties properties,
                                     ProviderRuntimeState runtimeState,
                                     InMemoryProviderCallLogRecorder recorder,
                                     ProviderCallExecutor callExecutor,
                                     List<MusicProvider> providers) {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("test");
        ProviderRegistry registry = new ProviderRegistry(providers, properties, env);
        CacheProperties cacheProperties = new CacheProperties();
        return new ProviderManager(registry, properties,
                new CaffeineProviderQueryCache(cacheProperties), new CacheTtlPolicy(cacheProperties),
                new SingleFlight(), new RateLimiterRegistry(properties), callExecutor,
                new CircuitBreakerRegistry(properties, CLOCK), runtimeState, recorder,
                new ProviderUsageStats(), new DefaultCostEstimator(properties), Sleeper.noop(), CLOCK);
    }

    public static RecognitionRequest rawRequest(String clipId) {
        return new RecognitionRequest(RecognitionInputType.RAW_AUDIO, clipId, null, null, "consent-1", "zh");
    }

    public static RequestContext taskContext(String taskId) {
        return RequestContext.withTask(taskId, "user-1", 5, 2);
    }

    public static AuddClipAudioSource defaultClipSource() {
        return (userId, clipId) -> Optional.of(new AuddAudioClip(
                new byte[160044], "clip.wav", "audio/wav", 10_002));
    }

    public static AcrCloudRecognitionProvider provider(ProviderProperties properties, AcrCloudApiClient client,
                                                AuddClipAudioSource clipSource) {
        return new AcrCloudRecognitionProvider(properties, client, clipSource, new ObjectMapper(), CLOCK);
    }

    public static class FakeAcrCloudClient implements AcrCloudApiClient {
        final AtomicInteger uploads = new AtomicInteger();
        volatile AcrCloudApiResponse response = new AcrCloudApiResponse(200, "{}", null);
        volatile String lastAccessKey;
        volatile String lastAccessSecret;
        volatile byte[] lastAudio;

        @Override
        public AcrCloudApiResponse upload(String accessKey, String accessSecret,
                                          String fileName, String contentType, byte[] audio) {
            uploads.incrementAndGet();
            lastAccessKey = accessKey;
            lastAccessSecret = accessSecret;
            lastAudio = audio;
            return response;
        }
    }

    public static AcrCloudApiResponse json(int status, String body) {
        return new AcrCloudApiResponse(status, body, status == 429 ? Duration.ofSeconds(5) : null);
    }
}
