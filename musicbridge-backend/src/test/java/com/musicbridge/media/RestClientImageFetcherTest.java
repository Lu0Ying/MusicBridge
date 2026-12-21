package com.musicbridge.media;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 取图实现：用本机 HTTP 服务验证 307 跟随、Content-Type 白名单、2 MiB 上限与 404 分类。
 * <p>选择真实 loopback 服务而不是 MockRestServiceServer，是因为重定向由底层 HTTP 客户端处理，
 * 模拟响应无法证明"跟随重定向"这件事（CAA 正是 307 到 archive.org）。全程不访问外网。</p>
 */
class RestClientImageFetcherTest {

    private static final byte[] IMAGE = "fake-jpeg-bytes".getBytes(StandardCharsets.UTF_8);
    private static final int LARGE_BYTES = 3 * 1024 * 1024;

    private HttpServer server;
    private RestClientImageFetcher fetcher;
    private String base;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/image.jpg", exchange -> respond(exchange, 200, "image/jpeg", IMAGE));
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "/image.jpg");
            exchange.sendResponseHeaders(307, -1);
            exchange.close();
        });
        server.createContext("/missing", exchange -> {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.createContext("/error", exchange -> {
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.createContext("/html", exchange ->
                respond(exchange, 200, "text/html", "<html>error</html>".getBytes(StandardCharsets.UTF_8)));
        server.createContext("/large", exchange ->
                respond(exchange, 200, "image/jpeg", new byte[LARGE_BYTES]));
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        fetcher = new RestClientImageFetcher();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    /** CAA 的真实形态：307 跳到另一个路径后才给图；必须跟随并读到字节 */
    @Test
    void followsRedirectToImage() {
        FetchedImage image = fetcher.fetch(base + "/redirect", 2 * 1024 * 1024);

        assertEquals("image/jpeg", image.contentType());
        assertArrayEquals(IMAGE, image.bytes());
    }

    @Test
    void missingImageIsClassifiedAsNotFound() {
        CoverFetchException exception = assertThrows(CoverFetchException.class,
                () -> fetcher.fetch(base + "/missing", 2 * 1024 * 1024));

        assertEquals(CoverFetchException.Kind.NOT_FOUND, exception.kind());
    }

    @Test
    void serverErrorIsClassifiedAsUpstreamFailure() {
        CoverFetchException exception = assertThrows(CoverFetchException.class,
                () -> fetcher.fetch(base + "/error", 2 * 1024 * 1024));

        assertEquals(CoverFetchException.Kind.UPSTREAM_FAILED, exception.kind());
    }

    /** 上游把错误页当 200 返回：只能靠 Content-Type 白名单挡住 */
    @Test
    void htmlPayloadIsRejectedByContentTypeWhitelist() {
        CoverFetchException exception = assertThrows(CoverFetchException.class,
                () -> fetcher.fetch(base + "/html", 2 * 1024 * 1024));

        assertEquals(CoverFetchException.Kind.NOT_IMAGE, exception.kind());
    }

    /** 超过 2 MiB 直接失败，避免端点被当作下载通道 */
    @Test
    void oversizedImageIsRejected() {
        CoverFetchException exception = assertThrows(CoverFetchException.class,
                () -> fetcher.fetch(base + "/large", 2 * 1024 * 1024));

        assertEquals(CoverFetchException.Kind.TOO_LARGE, exception.kind());
    }

    @Test
    void probeRequiresReachableImage() {
        assertTrue(fetcher.probe(base + "/image.jpg"));
        assertTrue(fetcher.probe(base + "/redirect"));
        assertFalse(fetcher.probe(base + "/missing"));
        assertFalse(fetcher.probe(base + "/html"));
    }

    private void respond(HttpExchange exchange, int status, String contentType, byte[] body) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }
}
