package com.musicbridge.download;

import com.musicbridge.config.DownloadProperties;
import com.musicbridge.library.LibraryRecordingRow;
import com.musicbridge.library.LibraryRepository;
import com.musicbridge.provider.download.DownloadSourceDescriptor;
import com.musicbridge.security.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 下载任务：创建/幂等/用户隔离/状态转换/取消/网络与不完整流处理。
 */
class DownloadTaskServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String USER = "user-1";
    private static final String OTHER = "user-2";
    private static final String RECORDING = "22222222-2222-4222-8222-222222222222";
    private static final String LICENSE = "https://creativecommons.org/licenses/by/4.0/";

    private InMemoryDownloadTaskRepository repository;
    private DownloadSourceStore sourceStore;
    private LibraryRepository libraryRepository;
    private FakeRemoteClient remoteClient;
    private DownloadTaskService service;

    @BeforeEach
    void setUp() {
        repository = new InMemoryDownloadTaskRepository();
        sourceStore = new DownloadSourceStore();
        libraryRepository = mock(LibraryRepository.class);
        when(libraryRepository.findDetail(USER, RECORDING)).thenReturn(Optional.of(row()));
        remoteClient = new FakeRemoteClient();
        service = newService();
    }

    private DownloadTaskService newService() {
        return new DownloadTaskService(repository, sourceStore, remoteClient, libraryRepository,
                new DownloadProperties(), CLOCK);
    }

    private String issue(String providerId, boolean allowed, long size) {
        DownloadSourceDescriptor descriptor = new DownloadSourceDescriptor(
                providerId, "Internet Archive", "item-1/song.mp3", "晴天", List.of("周杰伦"), null,
                "song.mp3", "MP3", "audio/mpeg", size, "MP3", "CC BY 4.0", LICENSE,
                "https://archive.org/details/item-1", "https://archive.org/download/item-1/song.mp3",
                allowed, allowed ? null : "NOT_ALLOWED");
        return sourceStore.putAll(USER, RECORDING, List.of(descriptor), CLOCK, Duration.ofMinutes(15))
                .get(0).sourceId();
    }

    @Test
    void createIsIdempotentForActiveSourceAndIsolatedByUser() {
        String sourceId = issue("archiveorg", true, 5);
        DownloadTaskService.CreateResult first = service.create(USER, RECORDING, sourceId);
        assertFalse(first.deduplicated());
        assertEquals(DownloadTaskStatus.READY, first.task().status());
        assertEquals(0, first.task().bytesDownloaded());

        DownloadTaskService.CreateResult second = service.create(USER, RECORDING, sourceId);
        assertTrue(second.deduplicated());
        assertEquals(first.task().id(), second.task().id());
        assertEquals(1, service.page(USER, 0, 20).items().size());
        assertEquals(0, service.page(OTHER, 0, 20).items().size());
        assertThrows(ResourceNotFoundException.class,
                () -> service.get(OTHER, first.task().id()));
        assertThrows(ResourceNotFoundException.class,
                () -> service.create(OTHER, RECORDING, sourceId));
    }

    @Test
    void rejectsExpiredDeniedMockAndMalformedSources() {
        assertThrows(DownloadApiException.class,
                () -> service.create(USER, RECORDING, "33333333-3333-4333-8333-333333333333"));
        DownloadApiException denied = assertThrows(DownloadApiException.class,
                () -> service.create(USER, RECORDING, issue("archiveorg", false, 5)));
        assertEquals("DOWNLOAD_NOT_ALLOWED", denied.code());
        DownloadApiException mock = assertThrows(DownloadApiException.class,
                () -> service.create(USER, RECORDING, issue("mock-download", true, 5)));
        assertEquals("MOCK_SOURCE_NOT_USABLE", mock.code());
        assertThrows(com.musicbridge.web.InvalidRequestException.class,
                () -> service.create(USER, RECORDING, ""));
        assertEquals(0, service.page(USER, 0, 20).items().size());
    }

    @Test
    void successStreamsBytesAndCompletesWithProgress() {
        String sourceId = issue("archiveorg", true, 5);
        DownloadTaskService.CreateResult created = service.create(USER, RECORDING, sourceId);
        remoteClient.next = () -> stream("ID3ab", 5);
        DownloadTaskService.StreamHandle handle = service.beginStream(USER, created.task().id());
        assertEquals(DownloadTaskStatus.RUNNING, service.get(USER, created.task().id()).status());
        assertEquals(5L, handle.totalBytes());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.transfer(handle, out);

        assertArrayEquals("ID3ab".getBytes(StandardCharsets.ISO_8859_1), out.toByteArray());
        DownloadTaskRecord completed = service.get(USER, created.task().id());
        assertEquals(DownloadTaskStatus.COMPLETED, completed.status());
        assertEquals(5L, completed.bytesDownloaded());
        assertEquals(5L, completed.totalBytes());
        assertNotNull(completed.startedAt());
        assertNotNull(completed.finishedAt());
        assertThrows(DownloadApiException.class, () -> service.cancel(USER, created.task().id()));
    }

    @Test
    void incompleteStreamIsMarkedFailed() {
        String sourceId = issue("archiveorg", true, 5);
        String taskId = service.create(USER, RECORDING, sourceId).task().id();
        remoteClient.next = () -> stream("ID3", 5);
        DownloadTaskService.StreamHandle handle = service.beginStream(USER, taskId);
        service.transfer(handle, new ByteArrayOutputStream());

        DownloadTaskRecord task = service.get(USER, taskId);
        assertEquals(DownloadTaskStatus.FAILED, task.status());
        assertEquals("INCOMPLETE_FILE", task.errorCode());
        assertEquals(3L, task.bytesDownloaded());
    }

    @Test
    void sizeMismatchAndNetworkOpenFailuresAreRecorded() {
        String firstSource = issue("archiveorg", true, 5);
        String firstTask = service.create(USER, RECORDING, firstSource).task().id();
        remoteClient.next = () -> stream("ID3ab", 4);
        DownloadApiException mismatch = assertThrows(DownloadApiException.class,
                () -> service.beginStream(USER, firstTask));
        assertEquals("SIZE_MISMATCH", mismatch.code());
        assertEquals(DownloadTaskStatus.FAILED, service.get(USER, firstTask).status());
        assertEquals("SIZE_MISMATCH", service.get(USER, firstTask).errorCode());

        // 上一次已失败释放 active key，可再次创建
        String secondSource = issue("archiveorg", true, 5);
        String secondTask = service.create(USER, RECORDING, secondSource).task().id();
        remoteClient.next = () -> {
            throw new DownloadStreamException("NETWORK_ERROR", "网络中断", true);
        };
        DownloadApiException network = assertThrows(DownloadApiException.class,
                () -> service.beginStream(USER, secondTask));
        assertEquals("NETWORK_ERROR", network.code());
        assertEquals(DownloadTaskStatus.FAILED, service.get(USER, secondTask).status());
        assertEquals("NETWORK_ERROR", service.get(USER, secondTask).errorCode());
    }

    @Test
    void readErrorMarksFailedAndCancelDuringStreamWins() {
        String source1 = issue("archiveorg", true, 5);
        String task1 = service.create(USER, RECORDING, source1).task().id();
        remoteClient.next = () -> new FakeStream(new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("connection reset");
            }
        }, 5, "audio/mpeg");
        service.transfer(service.beginStream(USER, task1), new ByteArrayOutputStream());
        assertEquals(DownloadTaskStatus.FAILED, service.get(USER, task1).status());
        assertEquals("NETWORK_ERROR", service.get(USER, task1).errorCode());

        String source2 = issue("archiveorg", true, 5);
        String task2 = service.create(USER, RECORDING, source2).task().id();
        FakeStream cancellable = stream("ID3ab", 5);
        remoteClient.next = () -> cancellable;
        DownloadTaskService.StreamHandle handle = service.beginStream(USER, task2);
        DownloadTaskRecord cancelled = service.cancel(USER, task2);
        assertEquals(DownloadTaskStatus.CANCELLED, cancelled.status());
        service.transfer(handle, new ByteArrayOutputStream());
        assertEquals(DownloadTaskStatus.CANCELLED, service.get(USER, task2).status());
        assertTrue(cancellable.closed);
    }

    @Test
    void readFailureAfterRestartMarksSourceExpiredAndUserIsolationAppliesToCancel() {
        String sourceId = issue("archiveorg", true, 5);
        String taskId = service.create(USER, RECORDING, sourceId).task().id();
        assertThrows(ResourceNotFoundException.class, () -> service.cancel(OTHER, taskId));

        DownloadTaskService restarted = newService();
        DownloadApiException expired = assertThrows(DownloadApiException.class,
                () -> restarted.beginStream(USER, taskId));
        assertEquals("SOURCE_EXPIRED", expired.code());
        assertEquals(DownloadTaskStatus.FAILED, restarted.get(USER, taskId).status());
        assertEquals("SOURCE_EXPIRED", restarted.get(USER, taskId).errorCode());
    }

    @Test
    void cancelledReadyTaskCanBeRecreatedWithNewActiveKey() {
        String sourceId = issue("archiveorg", true, 5);
        String first = service.create(USER, RECORDING, sourceId).task().id();
        assertEquals(DownloadTaskStatus.CANCELLED, service.cancel(USER, first).status());
        DownloadTaskService.CreateResult second = service.create(USER, RECORDING, sourceId);
        assertFalse(second.deduplicated());
        assertFalse(first.equals(second.task().id()));
        assertEquals(2, service.page(USER, 0, 20).items().size());
    }

    private static FakeStream stream(String content, long contentLength) {
        return new FakeStream(new ByteArrayInputStream(content.getBytes(StandardCharsets.ISO_8859_1)),
                contentLength, "audio/mpeg");
    }

    private static LibraryRecordingRow row() {
        return new LibraryRecordingRow(NOW, false, "RECOGNITION", RECORDING, "晴天", List.of("周杰伦"),
                269_000, "ORIGINAL", "work-1", "晴天", null, true, null, null, null, null, null,
                null, "叶惠美", LocalDate.of(2003, 1, 1), "TW", "official", "CD", true);
    }

    private static final class FakeRemoteClient implements RemoteDownloadClient {
        private ThrowingSupplier next;

        @Override
        public RemoteDownloadStream open(String sourceUrl, String expectedFormat, long maxBytes) {
            try {
                return next.get();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new DownloadStreamException("NETWORK_ERROR", "open failed", true, e);
            }
        }

        private interface ThrowingSupplier {
            RemoteDownloadStream get() throws Exception;
        }
    }

    private static final class FakeStream implements RemoteDownloadStream {
        private final InputStream input;
        private final long contentLength;
        private final String contentType;
        private boolean closed;

        private FakeStream(InputStream input, long contentLength, String contentType) {
            this.input = input;
            this.contentLength = contentLength;
            this.contentType = contentType;
        }

        @Override
        public InputStream input() {
            return input;
        }

        @Override
        public long contentLength() {
            return contentLength;
        }

        @Override
        public String contentType() {
            return contentType;
        }

        @Override
        public String finalUrl() {
            return "https://archive.org/download/item-1/song.mp3";
        }

        @Override
        public void close() {
            closed = true;
            try {
                input.close();
            } catch (IOException ignored) {
                // ignore
            }
        }
    }
}
