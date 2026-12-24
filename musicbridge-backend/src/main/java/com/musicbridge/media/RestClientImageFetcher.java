package com.musicbridge.media;

import com.musicbridge.provider.http.HttpClientSupport;
import org.springframework.http.MediaType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.util.Locale;
import java.util.Set;

/**
 * 图片读取实现：GET → 内存字节，跟随上游 3xx（CAA 会 307 到 archive.org）。
 * <p>约束：建连 5 s / 读取 10 s、单次 ≤ 2 MiB、Content-Type 必须为 JPEG/PNG、不写任何本地文件。
 * 上游把错误页当 200 返回的情况由 Content-Type 白名单拦截。</p>
 */
@Component
public class RestClientImageFetcher implements ImageFetcher {

    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 10000;
    private static final Set<String> ALLOWED_TYPES = Set.of("image/jpeg", "image/png", "image/jpg");

    private final RestClient restClient;

    @Autowired
    public RestClientImageFetcher() {
        this(HttpClientSupport.builder(CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS));
    }

    RestClientImageFetcher(RestClient.Builder builder) {
        this.restClient = builder.build();
    }

    @Override
    public FetchedImage fetch(String url, int maxBytes) {
        try {
            return restClient.get().uri(url).exchange((request, response) -> {
                int status = response.getStatusCode().value();
                if (status == 404) {
                    throw new CoverFetchException(CoverFetchException.Kind.NOT_FOUND, "封面来源返回 404");
                }
                if (status < 200 || status >= 300) {
                    throw new CoverFetchException(CoverFetchException.Kind.UPSTREAM_FAILED,
                            "封面来源返回 " + status);
                }
                String contentType = contentTypeOf(response.getHeaders().getContentType());
                if (!ALLOWED_TYPES.contains(contentType)) {
                    throw new CoverFetchException(CoverFetchException.Kind.NOT_IMAGE,
                            "封面 Content-Type 不在白名单");
                }
                byte[] bytes = readAtMost(response.getBody(), maxBytes);
                return new FetchedImage(bytes, canonicalType(contentType));
            }, true);
        } catch (ResourceAccessException e) {
            throw timeoutOrFailed(e);
        }
    }

    @Override
    public boolean probe(String url) {
        try {
            return Boolean.TRUE.equals(restClient.get().uri(url).exchange((request, response) -> {
                int status = response.getStatusCode().value();
                if (status < 200 || status >= 300) {
                    return false;
                }
                String contentType = contentTypeOf(response.getHeaders().getContentType());
                if (!ALLOWED_TYPES.contains(contentType)) {
                    return false;
                }
                // 只读首字节即可证明确实能取到内容，避免为探测而整图下载
                return response.getBody().read() >= 0;
            }, true));
        } catch (ResourceAccessException e) {
            throw timeoutOrFailed(e);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private CoverFetchException timeoutOrFailed(ResourceAccessException e) {
        if (e.getCause() instanceof SocketTimeoutException) {
            return new CoverFetchException(CoverFetchException.Kind.TIMEOUT, "封面来源超时", e);
        }
        return new CoverFetchException(CoverFetchException.Kind.UPSTREAM_FAILED, "封面来源不可达", e);
    }

    private byte[] readAtMost(InputStream body, int maxBytes) {
        try (InputStream input = body) {
            byte[] buffer = new byte[8192];
            java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new CoverFetchException(CoverFetchException.Kind.TOO_LARGE,
                            "封面超过 " + maxBytes + " 字节上限");
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        } catch (IOException e) {
            throw new CoverFetchException(CoverFetchException.Kind.UPSTREAM_FAILED, "封面读取中断", e);
        }
    }

    private String contentTypeOf(MediaType mediaType) {
        return mediaType == null ? "" : mediaType.getType().toLowerCase(Locale.ROOT)
                + "/" + mediaType.getSubtype().toLowerCase(Locale.ROOT);
    }

    private String canonicalType(String contentType) {
        return "image/jpg".equals(contentType) ? "image/jpeg" : contentType;
    }
}
