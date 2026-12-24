package com.musicbridge.download;

import com.musicbridge.config.DownloadProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 基于 HttpURLConnection 的远程文件流客户端。
 * <p>只接受 Provider 生成的地址；手动跟随重定向并限制协议与主机（生产为 archive.org 及其子域，
 * 本机回环仅用于测试）。读取响应头、Content-Type、Content-Length 与文件头后才开始转发，
 * 防止 HTML 错误页或格式不符的内容被当作音乐文件。</p>
 */
@Component
public class HttpDownloadRemoteClient implements RemoteDownloadClient {

    private static final int MAX_REDIRECTS = 5;
    private static final String USER_AGENT = "MusicBridge/0.1 (local desktop music tool)";

    private final int connectTimeoutMs;
    private final int readTimeoutMs;

    @Autowired
    public HttpDownloadRemoteClient(DownloadProperties properties) {
        this.connectTimeoutMs = Math.max(100, properties.getConnectTimeoutMs());
        this.readTimeoutMs = Math.max(100, properties.getReadTimeoutMs());
    }

    public HttpDownloadRemoteClient(int connectTimeoutMs, int readTimeoutMs) {
        this.connectTimeoutMs = Math.max(100, connectTimeoutMs);
        this.readTimeoutMs = Math.max(100, readTimeoutMs);
    }

    @Override
    public RemoteDownloadStream open(String sourceUrl, String expectedFormat, long maxBytes) {
        URI current = parseAndValidate(sourceUrl);
        HttpURLConnection connection = null;
        try {
            for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
                connection = openConnection(current);
                int status = connection.getResponseCode();
                if (isRedirect(status)) {
                    String location = connection.getHeaderField("Location");
                    connection.disconnect();
                    connection = null;
                    if (location == null || location.isBlank()) {
                        throw new DownloadStreamException("INVALID_REDIRECT", "来源返回重定向但缺少 Location", false);
                    }
                    URI next;
                    try {
                        next = current.resolve(location.trim());
                    } catch (IllegalArgumentException e) {
                        throw new DownloadStreamException("INVALID_REDIRECT", "来源重定向地址非法", false, e);
                    }
                    current = validateRedirect(current, next);
                    if (redirects == MAX_REDIRECTS) {
                        throw new DownloadStreamException("TOO_MANY_REDIRECTS", "来源重定向次数过多", false);
                    }
                    continue;
                }
                if (status == 404) {
                    throw new DownloadStreamException("SOURCE_NOT_FOUND", "来源文件不存在", false);
                }
                if (status == 429) {
                    throw new DownloadStreamException("UPSTREAM_LIMITED", "来源限流", true);
                }
                if (status == 401 || status == 403) {
                    throw new DownloadStreamException("SOURCE_FORBIDDEN", "来源拒绝访问该文件", false);
                }
                if (status >= 500) {
                    throw new DownloadStreamException("UPSTREAM_UNAVAILABLE", "来源服务暂不可用", true);
                }
                if (status != 200) {
                    throw new DownloadStreamException("HTTP_" + status, "来源返回 HTTP " + status, false);
                }
                long contentLength = connection.getContentLengthLong();
                if (contentLength == 0) {
                    throw new DownloadStreamException("EMPTY_FILE", "来源文件为空", false);
                }
                if (contentLength > maxBytes) {
                    throw new DownloadStreamException("SIZE_TOO_LARGE", "来源文件超过大小上限", false);
                }
                String rawType = connection.getContentType();
                String contentType = normalizeContentType(rawType);
                if (!acceptableContentType(contentType)) {
                    throw new DownloadStreamException("INVALID_CONTENT_TYPE",
                            "来源响应不是音频文件（Content-Type=" + contentType + "）", false);
                }
                InputStream raw = connection.getInputStream();
                byte[] header = raw.readNBytes(16);
                String sniffed = sniffFormat(header);
                if (sniffed == null) {
                    raw.close();
                    throw new DownloadStreamException("INVALID_FILE_FORMAT", "来源内容不是受支持的音频文件", false);
                }
                if (expectedFormat != null && !expectedFormat.isBlank()
                        && !expectedFormat.equalsIgnoreCase(sniffed)) {
                    raw.close();
                    throw new DownloadStreamException("FORMAT_MISMATCH",
                            "来源文件格式与描述不一致（期望 " + expectedFormat + "，实际 " + sniffed + "）", false);
                }
                InputStream combined = new SequenceInputStream(new ByteArrayInputStream(header), raw);
                return new HttpRemoteDownloadStream(connection, combined, contentLength,
                        contentType, current.toString());
            }
            throw new DownloadStreamException("TOO_MANY_REDIRECTS", "来源重定向次数过多", false);
        } catch (DownloadStreamException e) {
            disconnectQuietly(connection);
            throw e;
        } catch (java.net.SocketTimeoutException e) {
            disconnectQuietly(connection);
            throw new DownloadStreamException("SOURCE_TIMEOUT", "来源响应超时", true, e);
        } catch (IOException e) {
            disconnectQuietly(connection);
            throw new DownloadStreamException("NETWORK_ERROR", "来源网络异常: " + safeMessage(e), true, e);
        }
    }

    private HttpURLConnection openConnection(URI uri) throws IOException {
        URLConnection raw = uri.toURL().openConnection();
        if (!(raw instanceof HttpURLConnection connection)) {
            throw new DownloadStreamException("UNSUPPORTED_PROTOCOL", "仅支持 HTTP/HTTPS 来源", false);
        }
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(connectTimeoutMs);
        connection.setReadTimeout(readTimeoutMs);
        connection.setRequestMethod("GET");
        connection.setRequestProperty("User-Agent", USER_AGENT);
        connection.setRequestProperty("Accept", "*/*");
        return connection;
    }

    private static URI parseAndValidate(String raw) {
        URI uri;
        try {
            uri = URI.create(raw == null ? "" : raw.trim());
        } catch (IllegalArgumentException e) {
            throw new DownloadStreamException("INVALID_SOURCE_URL", "来源地址非法", false, e);
        }
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null) {
            throw new DownloadStreamException("INVALID_SOURCE_URL", "来源地址不符合安全要求", false);
        }
        if (!allowedHost(uri)) {
            throw new DownloadStreamException("SOURCE_HOST_NOT_ALLOWED", "来源域名不在允许范围", false);
        }
        return uri;
    }

    private static URI validateRedirect(URI current, URI next) {
        URI normalized = next.normalize();
        if (normalized.getScheme() == null || normalized.getHost() == null || normalized.getUserInfo() != null) {
            throw new DownloadStreamException("INVALID_REDIRECT", "来源重定向地址不符合安全要求", false);
        }
        if (!allowedHost(normalized)) {
            throw new DownloadStreamException("REDIRECT_NOT_ALLOWED", "来源重定向到未授权域名", false);
        }
        return normalized;
    }

    private static boolean allowedHost(URI uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean loopback = host.equals("127.0.0.1") || host.equals("localhost") || host.equals("::1");
        if (scheme.equals("http") && loopback) {
            return true;
        }
        if (!scheme.equals("https")) {
            return false;
        }
        if (loopback) {
            return true;
        }
        return host.equals("archive.org") || host.endsWith(".archive.org");
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static String normalizeContentType(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        int semicolon = raw.indexOf(';');
        return (semicolon >= 0 ? raw.substring(0, semicolon) : raw).trim().toLowerCase(Locale.ROOT);
    }

    private static boolean acceptableContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return true;
        }
        if (contentType.startsWith("audio/")) {
            return true;
        }
        return contentType.equals("application/octet-stream")
                || contentType.equals("binary/octet-stream")
                || contentType.equals("video/mp4");
    }

    static String sniffFormat(byte[] header) {
        if (header == null || header.length < 4) {
            return null;
        }
        String latin = new String(header, StandardCharsets.ISO_8859_1);
        if (latin.startsWith("ID3")) {
            return "MP3";
        }
        if (header.length >= 2 && (header[0] & 0xff) == 0xff && (header[1] & 0xe0) == 0xe0) {
            int layerBits = (header[1] >> 1) & 0x03;
            return layerBits == 0 ? null : "MP3";
        }
        if (header.length >= 12 && latin.startsWith("RIFF") && latin.regionMatches(8, "WAVE", 0, 4)) {
            return "WAV";
        }
        if (latin.startsWith("fLaC")) {
            return "FLAC";
        }
        if (latin.startsWith("OggS")) {
            return "OGG";
        }
        if (header.length >= 8 && latin.regionMatches(4, "ftyp", 0, 4)) {
            return "M4A";
        }
        return null;
    }

    private static String safeMessage(IOException e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    private static void disconnectQuietly(HttpURLConnection connection) {
        if (connection != null) {
            try {
                connection.disconnect();
            } catch (RuntimeException ignored) {
                // 忽略断开异常
            }
        }
    }

    private static final class HttpRemoteDownloadStream implements RemoteDownloadStream {

        private final HttpURLConnection connection;
        private final InputStream input;
        private final long contentLength;
        private final String contentType;
        private final String finalUrl;
        private boolean closed;

        private HttpRemoteDownloadStream(HttpURLConnection connection, InputStream input,
                                         long contentLength, String contentType, String finalUrl) {
            this.connection = connection;
            this.input = input;
            this.contentLength = contentLength;
            this.contentType = contentType;
            this.finalUrl = finalUrl;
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
            return finalUrl;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            try {
                input.close();
            } catch (IOException ignored) {
                // 关闭流异常忽略
            }
            disconnectQuietly(connection);
        }
    }
}
