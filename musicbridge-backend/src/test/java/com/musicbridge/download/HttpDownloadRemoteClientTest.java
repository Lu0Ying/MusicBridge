package com.musicbridge.download;

import com.musicbridge.config.DownloadProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 远程下载流客户端：只接受安全主机、校验响应类型/文件头/大小并处理 HTTP 错误与超时。
 */
class HttpDownloadRemoteClientTest {

    private HttpServer server;
    private int port;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.createContext("/good.mp3", exchange -> {
            byte[] body = "ID3good-audio-bytes".getBytes(StandardCharsets.ISO_8859_1);
            exchange.getResponseHeaders().add("Content-Type", "audio/mpeg");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/html", exchange -> {
            byte[] body = "<html>error</html>".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/missing", exchange -> {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.createContext("/slow", exchange -> {
            try {
                Thread.sleep(600);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            exchange.getResponseHeaders().add("Content-Type", "audio/mpeg");
            exchange.sendResponseHeaders(200, 3);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write("ID3".getBytes(StandardCharsets.ISO_8859_1));
            }
        });
        server.setExecutor(null);
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private HttpDownloadRemoteClient client(int readTimeoutMs) {
        return new HttpDownloadRemoteClient(500, readTimeoutMs);
    }

    @Test
    void streamsValidatedAudioWithContentLength() throws Exception {
        try (RemoteDownloadStream stream = client(2000)
                .open("http://127.0.0.1:" + port + "/good.mp3", "MP3", 1024)) {
            assertEquals("audio/mpeg", stream.contentType());
            assertEquals(19L, stream.contentLength());
            byte[] bytes = stream.input().readAllBytes();
            assertArrayEquals("ID3good-audio-bytes".getBytes(StandardCharsets.ISO_8859_1), bytes);
            assertTrue(stream.finalUrl().startsWith("http://127.0.0.1"));
        }
    }

    @Test
    void rejectsHtmlFormatMismatchMissingAndTooLarge() {
        DownloadStreamException html = assertThrows(DownloadStreamException.class,
                () -> client(2000).open("http://127.0.0.1:" + port + "/html", "MP3", 1024));
        assertEquals("INVALID_CONTENT_TYPE", html.code());

        DownloadStreamException format = assertThrows(DownloadStreamException.class,
                () -> client(2000).open("http://127.0.0.1:" + port + "/good.mp3", "FLAC", 1024));
        assertEquals("FORMAT_MISMATCH", format.code());

        DownloadStreamException missing = assertThrows(DownloadStreamException.class,
                () -> client(2000).open("http://127.0.0.1:" + port + "/missing", "MP3", 1024));
        assertEquals("SOURCE_NOT_FOUND", missing.code());

        DownloadStreamException tooLarge = assertThrows(DownloadStreamException.class,
                () -> client(2000).open("http://127.0.0.1:" + port + "/good.mp3", "MP3", 5));
        assertEquals("SIZE_TOO_LARGE", tooLarge.code());
    }

    @Test
    void rejectsExternalHostsAndTimesOut() {
        DownloadStreamException host = assertThrows(DownloadStreamException.class,
                () -> client(2000).open("https://example.com/song.mp3", "MP3", 1024));
        assertEquals("SOURCE_HOST_NOT_ALLOWED", host.code());

        DownloadStreamException timeout = assertThrows(DownloadStreamException.class,
                () -> client(150).open("http://127.0.0.1:" + port + "/slow", "MP3", 1024));
        assertEquals("SOURCE_TIMEOUT", timeout.code());
        assertTrue(timeout.retryable());
    }

    @SuppressWarnings("unused")
    private static byte[] concat(byte[]... parts) {
        return Arrays.stream(parts).reduce(new byte[0], (left, right) -> {
            byte[] merged = new byte[left.length + right.length];
            System.arraycopy(left, 0, merged, 0, left.length);
            System.arraycopy(right, 0, merged, left.length, right.length);
            return merged;
        });
    }
}
