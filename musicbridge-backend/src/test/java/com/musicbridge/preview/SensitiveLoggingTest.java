package com.musicbridge.preview;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.manager.ProviderManager;
import com.musicbridge.provider.recognition.RecognitionInputType;
import com.musicbridge.recognition.CandidateAccessService;
import com.musicbridge.recognition.CandidateContext;
import com.musicbridge.recognition.RecognitionCandidateRecord;
import com.musicbridge.recognition.RecognitionTaskRecord;
import com.musicbridge.recognition.RecognitionTaskStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 敏感信息不得进入日志：运行时抓取 + 源码级静态扫描。
 * <p>第三方直链常带签名参数，一旦整条打进日志等于把凭据写进日志文件，
 * 因此这里既验证失败路径实际输出的日志，也对既有 logger 调用做静态兜底。</p>
 */
class SensitiveLoggingTest {

    private static final Instant NOW = Instant.parse("2026-12-21T00:00:00Z");
    private static final String TASK_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String CANDIDATE_ID = "11111111-1111-4111-8111-111111111111";
    private static final String SIGNED_URL =
            "https://audio-ssl.itunes.apple.com/itunes-assets/preview.m4a?token=SECRET-TOKEN-123";

    private ProviderManager providerManager;
    private PreviewService service;

    @BeforeEach
    void setUp() {
        CandidateAccessService accessService = mock(CandidateAccessService.class);
        providerManager = mock(ProviderManager.class);
        PreviewProperties properties = new PreviewProperties();
        properties.setTermsVerified(true);
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        service = new PreviewService(accessService, providerManager,
                new PreviewDescriptorStore(properties, clock), new PreviewCompliance(properties),
                mock(PreviewUpstreamClient.class), clock);

        when(accessService.require("local-user", TASK_ID, CANDIDATE_ID))
                .thenReturn(new CandidateContext(task(), candidate()));
    }

    @Test
    void providerFailureLogsDoNotContainSignedUrlOrToken() {
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        Level previousLevel = root.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        root.addAppender(appender);
        root.setLevel(Level.DEBUG);
        try {
            // 上游把带签名的直链写进异常消息，用来检验日志链路是否会原样透出
            when(providerManager.describePreview(any(), any()))
                    .thenThrow(ProviderException.temporary("itunes",
                            "GET " + SIGNED_URL + " 失败", null));

            service.describe("local-user", TASK_ID, CANDIDATE_ID);
        } finally {
            root.detachAppender(appender);
            root.setLevel(previousLevel);
        }

        String logs = appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .collect(Collectors.joining("\n"));
        assertFalse(logs.contains("SECRET-TOKEN-123"), "日志中出现签名参数");
        assertFalse(logs.contains("audio-ssl.itunes.apple.com"), "日志中出现第三方完整地址");
    }

    /** 源码级兜底：logger 调用行不得直接拼接直链、Token 或凭据字段 */
    @Test
    void loggerStatementsDoNotReferenceSensitiveFields() throws IOException {
        Path sourceRoot = Path.of("src/main/java");
        assertTrue(Files.isDirectory(sourceRoot), "测试需在模块目录下运行");

        try (Stream<Path> files = Files.walk(sourceRoot)) {
            List<String> offenders = files.filter(path -> path.toString().endsWith(".java"))
                    .flatMap(path -> readLines(path, path.toString()))
                    .filter(SensitiveLoggingTest::isLoggerCall)
                    .filter(line -> containsAny(line, "sourceUrl", "previewUrl", "apiKey", "APPLE_API",
                            "password", "token=", "Bearer "))
                    .collect(Collectors.toList());
            assertTrue(offenders.isEmpty(), "存在可能泄露敏感信息的日志调用: " + offenders);
        }
    }

    private Stream<String> readLines(Path path, String fileName) {
        try {
            return Files.readAllLines(path, StandardCharsets.UTF_8).stream()
                    .map(line -> fileName + ":" + line.trim());
        } catch (IOException e) {
            throw new IllegalStateException("读取源文件失败: " + fileName, e);
        }
    }

    private static boolean isLoggerCall(String line) {
        String lower = line.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("log.") || lower.contains("logger.");
    }

    private static boolean containsAny(String line, String... needles) {
        for (String needle : needles) {
            if (line.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private RecognitionTaskRecord task() {
        return new RecognitionTaskRecord(TASK_ID, "local-user", RecognitionInputType.AUDIO_FINGERPRINT,
                null, null, "f".repeat(64), "dedupe", null, RecognitionTaskStatus.SUCCEEDED,
                "audd", 1, null, null, 1, 0, "trace", NOW, NOW, NOW, NOW.plusSeconds(86_400));
    }

    private RecognitionCandidateRecord candidate() {
        return new RecognitionCandidateRecord(CANDIDATE_ID, TASK_ID, 0, "晴天", List.of("周杰倫"),
                "葉惠美", 269_000, null, new BigDecimal("0.920"),
                Map.of("ISRC", "TW-A12-03-00001"), null, NOW);
    }
}
