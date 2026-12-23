package com.musicbridge.download;

import com.musicbridge.library.LibraryRepository;
import com.musicbridge.provider.download.DownloadSourceDescriptor;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.web.InvalidRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * 下载任务服务：创建、查询、取消与流式转发。
 * <p>完整音乐文件只在远程来源与 Electron 主进程之间经后端流式转发，不写入数据库或后端磁盘。
 * 任务状态由带前置状态条件的 SQL 更新，取消通过内存标志与关闭活动流及时生效。</p>
 */
@Service
public class DownloadTaskService {

    private static final Logger log = LoggerFactory.getLogger(DownloadTaskService.class);
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;
    private static final long MAX_OFFSET = 10_000_000L;
    private static final int BUFFER_SIZE = 16 * 1024;
    private static final long PROGRESS_BYTES_INTERVAL = 256 * 1024;
    private static final long PROGRESS_TIME_INTERVAL_NANOS = 500_000_000L;

    private final DownloadTaskRepository repository;
    private final DownloadSourceStore sourceStore;
    private final RemoteDownloadClient remoteClient;
    private final LibraryRepository libraryRepository;
    private final long maxFileBytes;
    private final Clock clock;

    private final Map<String, DownloadSourceDescriptor> runtimeSources = new ConcurrentHashMap<>();
    private final Map<String, AtomicBoolean> cancelFlags = new ConcurrentHashMap<>();
    private final Map<String, Closeable> activeStreams = new ConcurrentHashMap<>();

    public DownloadTaskService(DownloadTaskRepository repository,
                               DownloadSourceStore sourceStore,
                               RemoteDownloadClient remoteClient,
                               LibraryRepository libraryRepository,
                               com.musicbridge.config.DownloadProperties properties,
                               Clock clock) {
        this.repository = repository;
        this.sourceStore = sourceStore;
        this.remoteClient = remoteClient;
        this.libraryRepository = libraryRepository;
        this.maxFileBytes = Math.max(1, properties.getMaxFileBytes());
        this.clock = clock;
    }

    public CreateResult create(String userId, String recordingId, String sourceId) {
        String recId = requireUuid(recordingId, "recordingId 格式非法");
        if (sourceId == null || sourceId.isBlank() || sourceId.length() > 128) {
            throw new InvalidRequestException("sourceId 格式非法");
        }
        libraryRepository.findDetail(userId, recId)
                .orElseThrow(() -> new ResourceNotFoundException("曲目不存在"));
        DownloadSourceDescriptor descriptor = sourceStore.find(userId, recId, sourceId, clock)
                .orElseThrow(() -> DownloadApiException.conflict("SOURCE_EXPIRED",
                        "来源已过期或不存在，请重新查询可用来源"));
        if (descriptor == null || !descriptor.downloadAllowed() || !descriptor.usable()) {
            throw DownloadApiException.forbidden("DOWNLOAD_NOT_ALLOWED",
                    "该来源未明确允许完整下载或缺少许可信息");
        }
        if (isMockProvider(descriptor.providerId())) {
            throw DownloadApiException.forbidden("MOCK_SOURCE_NOT_USABLE",
                    "示例来源不可作为正式下载任务");
        }
        if (descriptor.sizeBytes() != null && descriptor.sizeBytes() > maxFileBytes) {
            throw DownloadApiException.forbidden("FILE_TOO_LARGE", "来源文件超过大小上限");
        }
        var existing = repository.findActive(userId, recId, descriptor.providerId(),
                descriptor.sourceKey());
        if (existing.isPresent()) {
            return new CreateResult(existing.get(), true);
        }
        Instant now = clock.instant();
        DownloadTaskRecord task = new DownloadTaskRecord(
                UUID.randomUUID().toString(), userId, recId, descriptor.providerId(), sourceId,
                descriptor.sourceKey(), descriptor.fileName(), descriptor.format(), descriptor.mimeType(),
                descriptor.sizeBytes(), 0L, descriptor.sizeBytes(), descriptor.license(),
                descriptor.licenseUrl(), descriptor.pageUrl(), DownloadTaskStatus.READY,
                null, null, now, null, null);
        try {
            repository.insert(task);
        } catch (DuplicateKeyException e) {
            DownloadTaskRecord concurrent = repository.findActive(userId, recId,
                            descriptor.providerId(), descriptor.sourceKey())
                    .orElseThrow(() -> e);
            return new CreateResult(concurrent, true);
        }
        runtimeSources.put(task.id(), descriptor);
        log.info("下载任务已创建 taskId={} recordingId={} provider={} format={} size={}",
                task.id(), recId, descriptor.providerId(), descriptor.format(), descriptor.sizeBytes());
        return new CreateResult(task, false);
    }

    public DownloadTaskRecord get(String userId, String taskId) {
        String id = requireUuid(taskId, "taskId 格式非法");
        return repository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new ResourceNotFoundException("下载任务不存在"));
    }

    public TaskPage page(String userId, Integer page, Integer size) {
        int resolvedPage = page == null ? 0 : page;
        int resolvedSize = size == null ? DEFAULT_PAGE_SIZE : size;
        if (resolvedPage < 0) {
            throw new InvalidRequestException("page 不能为负数");
        }
        if (resolvedSize < 1 || resolvedSize > MAX_PAGE_SIZE) {
            throw new InvalidRequestException("size 必须在 1–100 之间");
        }
        long offset = (long) resolvedPage * resolvedSize;
        if (offset > MAX_OFFSET) {
            throw new InvalidRequestException("page 超出允许范围");
        }
        long total = repository.count(userId);
        List<DownloadTaskRecord> items = total == 0 ? List.of()
                : repository.findPage(userId, (int) offset, resolvedSize);
        int totalPages = total == 0 ? 0 : (int) ((total + resolvedSize - 1) / resolvedSize);
        return new TaskPage(items, resolvedPage, resolvedSize, total, totalPages);
    }

    public DownloadTaskRecord cancel(String userId, String taskId) {
        String id = requireUuid(taskId, "taskId 格式非法");
        DownloadTaskRecord task = repository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new ResourceNotFoundException("下载任务不存在"));
        if (task.status() == DownloadTaskStatus.CANCELLED) {
            return task;
        }
        if (task.status().terminal()) {
            throw DownloadApiException.conflict("DOWNLOAD_NOT_CANCELLABLE",
                    "任务已结束（" + task.status() + "），无法取消");
        }
        cancelFlags.computeIfAbsent(id, key -> new AtomicBoolean(false)).set(true);
        boolean cancelled = repository.markCancelled(id, clock.instant());
        Closeable stream = activeStreams.get(id);
        if (stream != null) {
            closeQuietly(stream);
        }
        if (!cancelled) {
            DownloadTaskRecord latest = repository.findByIdAndUserId(id, userId).orElse(task);
            if (latest.status() == DownloadTaskStatus.CANCELLED) {
                return latest;
            }
            throw DownloadApiException.conflict("DOWNLOAD_NOT_CANCELLABLE",
                    "任务已结束（" + latest.status() + "），无法取消");
        }
        runtimeSources.remove(id);
        log.info("下载任务已取消 taskId={} recordingId={}", id, task.recordingId());
        return repository.findByIdAndUserId(id, userId).orElse(task);
    }

    /** 桌面端在落盘/最终校验失败后回报，避免传输成功但本地未保存时任务显示完成 */
    public DownloadTaskRecord reportFailure(String userId, String taskId, String errorCode,
                                            String errorMessage) {
        String id = requireUuid(taskId, "taskId 格式非法");
        DownloadTaskRecord task = repository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new ResourceNotFoundException("下载任务不存在"));
        if (task.status() == DownloadTaskStatus.CANCELLED || task.status() == DownloadTaskStatus.FAILED) {
            return task;
        }
        String code = errorCode == null || errorCode.isBlank() ? "LOCAL_SAVE_FAILED"
                : errorCode.trim().toUpperCase(Locale.ROOT);
        if (code.length() > 64) {
            code = code.substring(0, 64);
        }
        String message = errorMessage == null || errorMessage.isBlank() ? "本地保存或校验失败" : errorMessage;
        repository.markLocalFailed(id, code, message, clock.instant());
        return repository.findByIdAndUserId(id, userId).orElse(task);
    }

    /**
     * 开始转发：校验任务 READY 并原子转 RUNNING，打开来源流并校验响应头/格式/大小。
     * 完成后调用方必须调用 {@link #transfer(StreamHandle, OutputStream)}。
     */
    public StreamHandle beginStream(String userId, String taskId) {
        String id = requireUuid(taskId, "taskId 格式非法");
        DownloadTaskRecord task = repository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new ResourceNotFoundException("下载任务不存在"));
        if (task.status() == DownloadTaskStatus.RUNNING) {
            throw DownloadApiException.conflict("DOWNLOAD_IN_PROGRESS", "下载任务正在执行");
        }
        if (task.status() != DownloadTaskStatus.READY) {
            throw DownloadApiException.conflict("INVALID_STATE",
                    "任务当前状态不允许下载：" + task.status());
        }
        DownloadSourceDescriptor descriptor = runtimeSources.get(id);
        if (descriptor == null) {
            repository.markFailed(id, "SOURCE_EXPIRED", "来源引用已失效，请重新查询来源", clock.instant());
            throw DownloadApiException.conflict("SOURCE_EXPIRED", "来源引用已失效，请重新查询来源");
        }
        if (!repository.markRunning(id, userId, clock.instant())) {
            DownloadTaskRecord latest = repository.findByIdAndUserId(id, userId).orElse(task);
            if (latest.status() == DownloadTaskStatus.RUNNING) {
                throw DownloadApiException.conflict("DOWNLOAD_IN_PROGRESS", "下载任务正在执行");
            }
            throw DownloadApiException.conflict("INVALID_STATE",
                    "任务当前状态不允许下载：" + latest.status());
        }
        cancelFlags.put(id, new AtomicBoolean(false));
        RemoteDownloadStream stream;
        try {
            stream = remoteClient.open(descriptor.sourceUrl(), descriptor.format(), maxFileBytes);
        } catch (DownloadStreamException e) {
            fail(id, e.code(), e.getMessage());
            runtimeSources.remove(id);
            cancelFlags.remove(id);
            throw DownloadApiException.upstream(e.code(), e.getMessage());
        } catch (RuntimeException e) {
            fail(id, "DOWNLOAD_FAILED", "打开来源流失败");
            runtimeSources.remove(id);
            cancelFlags.remove(id);
            throw DownloadApiException.upstream("DOWNLOAD_FAILED", "打开来源流失败");
        }
        long contentLength = stream.contentLength();
        Long expected = task.expectedSizeBytes();
        if (contentLength > maxFileBytes) {
            closeQuietly(stream);
            fail(id, "SIZE_TOO_LARGE", "来源文件超过大小上限");
            throw DownloadApiException.upstream("SIZE_TOO_LARGE", "来源文件超过大小上限");
        }
        if (contentLength > 0 && expected != null && expected > 0 && contentLength != expected) {
            closeQuietly(stream);
            fail(id, "SIZE_MISMATCH", "来源响应大小与来源描述不一致");
            throw DownloadApiException.upstream("SIZE_MISMATCH", "来源响应大小与来源描述不一致");
        }
        Long total = contentLength > 0 ? contentLength : (expected != null && expected > 0 ? expected : null);
        repository.updateProgress(id, 0L, total);
        activeStreams.put(id, stream);
        return new StreamHandle(id, userId, stream, total, expected,
                task.fileName(), task.format(), task.mimeType());
    }

    /**
     * 把远程流写入输出流并更新进度；完整读取后校验字节数再标记完成。
     * 取消、网络中断、源文件不完整或客户端中断都进入明确终态。
     */
    public void transfer(StreamHandle handle, OutputStream out) {
        String taskId = handle.taskId();
        long bytes = 0;
        long lastReportedBytes = 0;
        long lastReportedAt = System.nanoTime();
        try (RemoteDownloadStream stream = handle.stream()) {
            InputStream input = stream.input();
            byte[] buffer = new byte[BUFFER_SIZE];
            while (true) {
                if (isCancelled(taskId)) {
                    throw new CancelledException();
                }
                int read;
                try {
                    read = input.read(buffer);
                } catch (IOException e) {
                    if (isCancelled(taskId)) {
                        throw new CancelledException();
                    }
                    throw new DownloadStreamException("NETWORK_ERROR", "读取来源流失败", true, e);
                }
                if (read < 0) {
                    break;
                }
                if (read == 0) {
                    continue;
                }
                try {
                    out.write(buffer, 0, read);
                } catch (IOException e) {
                    if (isCancelled(taskId)) {
                        throw new CancelledException();
                    }
                    throw new ClientWriteException(e);
                }
                bytes += read;
                if (bytes > maxFileBytes) {
                    throw new DownloadStreamException("SIZE_TOO_LARGE", "下载文件超过大小上限", false);
                }
                long now = System.nanoTime();
                if (bytes - lastReportedBytes >= PROGRESS_BYTES_INTERVAL
                        || now - lastReportedAt >= PROGRESS_TIME_INTERVAL_NANOS) {
                    repository.updateProgress(taskId, bytes, handle.totalBytes());
                    lastReportedBytes = bytes;
                    lastReportedAt = now;
                }
            }
            Long expected = handle.expectedSizeBytes();
            if (expected != null && expected > 0 && bytes != expected) {
                throw new DownloadStreamException("INCOMPLETE_FILE",
                        "来源返回的字节数与预期不一致（预期 " + expected + "，实际 " + bytes + "）", false);
            }
            long contentLength = stream.contentLength();
            if (contentLength > 0 && bytes != contentLength) {
                throw new DownloadStreamException("INCOMPLETE_FILE",
                        "来源流提前结束（预期 " + contentLength + "，实际 " + bytes + "）", false);
            }
            if (bytes <= 0) {
                throw new DownloadStreamException("EMPTY_FILE", "下载内容为空", false);
            }
            if (isCancelled(taskId)) {
                throw new CancelledException();
            }
            Long total = handle.totalBytes() != null ? handle.totalBytes() : bytes;
            repository.updateProgress(taskId, bytes, total);
            boolean completed = repository.markCompleted(taskId, bytes, total, clock.instant());
            if (!completed) {
                repository.markCancelled(taskId, clock.instant());
            }
        } catch (CancelledException e) {
            repository.markCancelled(taskId, clock.instant());
            log.info("下载任务因取消中止 taskId={} bytes={}", taskId, bytes);
        } catch (ClientWriteException e) {
            if (isCancelled(taskId)) {
                repository.markCancelled(taskId, clock.instant());
            } else {
                repository.updateProgress(taskId, bytes, handle.totalBytes());
                fail(taskId, "CLIENT_ABORTED", "客户端中断接收，未保存完整文件");
            }
        } catch (DownloadStreamException e) {
            if (isCancelled(taskId)) {
                repository.markCancelled(taskId, clock.instant());
            } else {
                repository.updateProgress(taskId, bytes, handle.totalBytes());
                fail(taskId, e.code(), e.getMessage());
            }
        } catch (RuntimeException e) {
            if (!isCancelled(taskId)) {
                repository.updateProgress(taskId, bytes, handle.totalBytes());
                fail(taskId, "DOWNLOAD_FAILED", "下载过程发生异常");
            } else {
                repository.markCancelled(taskId, clock.instant());
            }
            log.warn("下载任务异常 taskId={}", taskId, e);
        } finally {
            activeStreams.remove(taskId);
            runtimeSources.remove(taskId);
            cancelFlags.remove(taskId);
        }
    }

    private void fail(String taskId, String code, String message) {
        repository.markFailed(taskId, code, message, clock.instant());
        log.warn("下载任务失败 taskId={} code={} message={}", taskId, code, message);
    }

    private boolean isCancelled(String taskId) {
        AtomicBoolean flag = cancelFlags.get(taskId);
        return flag != null && flag.get();
    }

    private static String requireUuid(String raw, String message) {
        if (raw == null || !UUID_PATTERN.matcher(raw).matches()) {
            throw new InvalidRequestException(message);
        }
        return raw;
    }

    private static boolean isMockProvider(String providerId) {
        return providerId != null && providerId.toLowerCase(Locale.ROOT).startsWith("mock-");
    }

    private static void closeQuietly(Closeable closeable) {
        try {
            closeable.close();
        } catch (IOException ignored) {
            // 忽略关闭异常
        }
    }

    public record CreateResult(DownloadTaskRecord task, boolean deduplicated) {
    }

    public record TaskPage(List<DownloadTaskRecord> items, int page, int size,
                           long totalElements, int totalPages) {
    }

    public record StreamHandle(String taskId, String userId, RemoteDownloadStream stream,
                               Long totalBytes, Long expectedSizeBytes,
                               String fileName, String format, String mimeType) {
    }

    private static final class CancelledException extends RuntimeException {
    }

    private static final class ClientWriteException extends RuntimeException {
        private ClientWriteException(IOException cause) {
            super(cause);
        }
    }
}
