package com.musicbridge.provider.argos;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.musicbridge.provider.error.ProviderErrorCode;
import com.musicbridge.provider.error.ProviderException;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 通过常驻 Python 子进程调用 argostranslate：
 * <ul>
 *   <li>进程只启动一次，Python 侧缓存已加载语言模型，避免每次翻译重复初始化；</li>
 *   <li>缺少 argostranslate 或语言模型时返回明确状态，不伪造译文；</li>
 *   <li>不记录歌词内容与异常详情，只保留通用错误码。</li>
 * </ul>
 */
@Component
public class ProcessArgosTranslateClient implements ArgosTranslateClient {

    private static final String SIDECAR_RESOURCE = "/scripts/argos_sidecar.py";
    private static final String DEFAULT_PYTHON = "python3";
    private static final long REQUEST_TIMEOUT_MS = 20_000L;
    private static final String PROVIDER_ID = "argos";

    private final ObjectMapper objectMapper;
    private final String pythonExecutable;
    private final String script;
    private final ExecutorService readerExecutor;
    private Process process;
    private BufferedWriter writer;
    private BufferedReader reader;

    @Autowired
    public ProcessArgosTranslateClient(ObjectMapper objectMapper) {
        this(objectMapper, System.getenv().getOrDefault("ARGOS_PYTHON", DEFAULT_PYTHON));
    }

    ProcessArgosTranslateClient(ObjectMapper objectMapper, String pythonExecutable) {
        this.objectMapper = objectMapper;
        this.pythonExecutable = pythonExecutable;
        this.script = loadScript();
        this.readerExecutor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "argos-sidecar-reader");
            thread.setDaemon(true);
            return thread;
        });
    }

    private static String loadScript() {
        try (InputStream stream = ProcessArgosTranslateClient.class.getResourceAsStream(SIDECAR_RESOURCE)) {
            if (stream == null) {
                return null;
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public ArgosModelStatus status(String sourceLanguage, String targetLanguage) {
        if (script == null) {
            return ArgosModelStatus.unavailable("ARGOS_NOT_INSTALLED", "缺少 Argos 侧车脚本");
        }
        try {
            JsonNode response = request(Map.of("op", "status", "source", sourceLanguage,
                    "target", targetLanguage));
            if (response.path("available").asBoolean(false)) {
                return ArgosModelStatus.ok();
            }
            return ArgosModelStatus.unavailable(
                    response.path("reason").asText("ARGOS_NOT_INSTALLED"),
                    response.path("detail").asText("Argos 语言模型不可用"));
        } catch (ProviderException e) {
            return ArgosModelStatus.unavailable("ARGOS_NOT_INSTALLED", "Argos 本地进程不可用");
        }
    }

    @Override
    public List<String> translate(List<String> lines, String sourceLanguage, String targetLanguage) {
        JsonNode response = request(Map.of("op", "translate", "source", sourceLanguage,
                "target", targetLanguage, "lines", lines));
        if (!response.path("ok").asBoolean(false)) {
            String error = response.path("error").asText("MODEL_MISSING");
            String detail = response.path("detail").asText("Argos 翻译失败");
            throw new ProviderException(PROVIDER_ID, ProviderErrorCode.UNSUPPORTED_INPUT,
                    detail, null, error, null, null, null);
        }
        JsonNode array = response.path("translations");
        if (!array.isArray()) {
            throw ProviderException.temporary(PROVIDER_ID, "Argos 返回格式异常", null);
        }
        List<String> result = new ArrayList<>();
        for (JsonNode item : array) {
            result.add(item.isTextual() ? item.asText() : "");
        }
        return result;
    }

    private synchronized JsonNode request(Map<String, Object> payload) {
        ensureProcess();
        try {
            writer.write(objectMapper.writeValueAsString(payload));
            writer.newLine();
            writer.flush();
            Future<String> future = readerExecutor.submit(() -> reader.readLine());
            String line;
            try {
                line = future.get(REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                future.cancel(true);
                destroyProcess();
                throw ProviderException.temporary(PROVIDER_ID, "Argos 侧车响应超时", null);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                destroyProcess();
                throw ProviderException.temporary(PROVIDER_ID, "Argos 侧车请求被中断", null);
            } catch (java.util.concurrent.ExecutionException e) {
                destroyProcess();
                throw ProviderException.temporary(PROVIDER_ID, "Argos 侧车读取失败", e.getCause());
            }
            if (line == null) {
                destroyProcess();
                throw ProviderException.temporary(PROVIDER_ID, "Argos 侧车已退出", null);
            }
            return objectMapper.readTree(line);
        } catch (IOException e) {
            destroyProcess();
            throw ProviderException.temporary(PROVIDER_ID, "Argos 侧车通信失败", e);
        }
    }

    private void ensureProcess() {
        if (process != null && process.isAlive() && writer != null && reader != null) {
            return;
        }
        destroyProcess();
        try {
            ProcessBuilder builder = new ProcessBuilder(pythonExecutable, "-u", "-c", script);
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            process = builder.start();
            writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            destroyProcess();
            throw ProviderException.of(PROVIDER_ID, ProviderErrorCode.CONFIG_ERROR,
                    "Argos Python 环境不可用", null);
        }
    }

    private void destroyProcess() {
        writer = null;
        reader = null;
        if (process != null) {
            process.destroyForcibly();
            process = null;
        }
    }

    @PreDestroy
    public void close() {
        destroyProcess();
        readerExecutor.shutdownNow();
    }
}
