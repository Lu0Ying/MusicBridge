package com.musicbridge.preview;

import org.springframework.stereotype.Component;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;

/**
 * 基于 {@link HttpURLConnection} 的试听上游客户端。
 * <p>用原始连接而不是 {@code RestClient}：这里需要把响应体作为流直接交给
 * {@code StreamingResponseBody} 转发，{@code RestClient} 的响应生命周期会在 exchange 返回时关闭流。
 * 仍然不引入新依赖。建连 8 秒、读取 20 秒（契约 C2）。</p>
 */
@Component
public class HttpPreviewUpstreamClient implements PreviewUpstreamClient {

    private final PreviewProperties properties;

    public HttpPreviewUpstreamClient(PreviewProperties properties) {
        this.properties = properties;
    }

    @Override
    public boolean probe(String url) {
        HttpURLConnection connection = null;
        try {
            connection = open(url);
            connection.setRequestProperty("Range", "bytes=0-1");
            int status = connection.getResponseCode();
            if (status != 200 && status != 206) {
                return false;
            }
            if (!PreviewMedia.isPlayable(connection.getContentType())) {
                return false;
            }
            try (InputStream body = connection.getInputStream()) {
                return body.read() >= 0;
            }
        } catch (IOException e) {
            return false;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    @Override
    public UpstreamStream openStream(String url, String rangeHeader) {
        HttpURLConnection connection;
        try {
            connection = open(url);
            if (rangeHeader != null && !rangeHeader.isBlank()) {
                connection.setRequestProperty("Range", rangeHeader);
            }
            int status = connection.getResponseCode();
            String contentType = connection.getContentType();
            long contentLength = connection.getContentLengthLong();
            String contentRange = connection.getHeaderField("Content-Range");
            String acceptRanges = connection.getHeaderField("Accept-Ranges");
            if (status >= 400) {
                InputStream error = connection.getErrorStream();
                if (error != null) {
                    error.close();
                }
                connection.disconnect();
                return new UpstreamStream(status, contentType, contentLength, contentRange, acceptRanges, null);
            }
            InputStream body = new ClosingInputStream(connection.getInputStream(), connection);
            return new UpstreamStream(status, contentType, contentLength, contentRange, acceptRanges, body);
        } catch (SocketTimeoutException e) {
            throw new PreviewUpstreamException(PreviewUpstreamException.Kind.TIMEOUT, "试听上游超时", e);
        } catch (IOException e) {
            throw new PreviewUpstreamException(PreviewUpstreamException.Kind.UPSTREAM_FAILED, "试听上游不可达", e);
        }
    }

    private HttpURLConnection open(String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(properties.getConnectTimeoutMs());
        connection.setReadTimeout(properties.getReadTimeoutMs());
        connection.setInstanceFollowRedirects(true);
        connection.setRequestMethod("GET");
        return connection;
    }

    /** 关闭响应体时一并断开连接，避免流未读完导致连接泄漏 */
    private static final class ClosingInputStream extends FilterInputStream {

        private final HttpURLConnection connection;

        private ClosingInputStream(InputStream in, HttpURLConnection connection) {
            super(in);
            this.connection = connection;
        }

        @Override
        public void close() throws IOException {
            try {
                super.close();
            } finally {
                connection.disconnect();
            }
        }
    }
}
