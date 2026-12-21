package com.musicbridge.media;

import com.musicbridge.metadata.fusion.FusedCover;
import com.musicbridge.recognition.RecognitionApiException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 封面候选与降级链。
 * <p>顺序由融合层决定（iTunes → CAA），本服务只负责"按顺序尝试、失败继续下一个、都不行就明确失败"。
 * 不缓存、不转存、不生成新图；占位图由桌面端渲染，后端只用 404 表达"没有"。</p>
 */
@Service
public class CoverService {

    /** 单次读取上限 2 MiB（与契约一致） */
    static final int MAX_BYTES = 2 * 1024 * 1024;
    /** 允许客户端请求的尺寸白名单：只有上游确实支持的两档 */
    private static final Set<Integer> ALLOWED_SIZES = Set.of(250, 500);
    private static final int DEFAULT_SIZE = 500;
    private static final Pattern SIZE_SEGMENT = Pattern.compile("\\d+x\\d+bb");

    private final ImageFetcher imageFetcher;

    public CoverService(ImageFetcher imageFetcher) {
        this.imageFetcher = imageFetcher;
    }

    /**
     * enrich 阶段的可达性探测：只探测首个候选。
     * <p>探测失败不等于"没有封面"，而是"来源存在但当前取不到"，因此保留 source 并给出 reason。</p>
     */
    public CoverProbe probe(List<FusedCover> covers) {
        if (covers == null || covers.isEmpty()) {
            return new CoverProbe(false, null, null, "COVER_NOT_FOUND");
        }
        FusedCover first = covers.get(0);
        try {
            return imageFetcher.probe(first.url())
                    ? new CoverProbe(true, first.source(), first.size(), null)
                    : new CoverProbe(false, first.source(), first.size(), "COVER_UPSTREAM_UNREACHABLE");
        } catch (CoverFetchException e) {
            return new CoverProbe(false, first.source(), first.size(), "COVER_UPSTREAM_UNREACHABLE");
        }
    }

    /**
     * 按顺序取图；全部失败时：全是 404 → 404 COVER_NOT_FOUND，否则 502 COVER_UPSTREAM_FAILED。
     */
    public CoverImage load(List<FusedCover> covers, Integer requestedSize) {
        int size = normalizeSize(requestedSize);
        if (covers == null || covers.isEmpty()) {
            throw RecognitionApiException.coverNotFound();
        }
        boolean allNotFound = true;
        int attempts = 0;
        for (FusedCover cover : covers) {
            attempts++;
            try {
                FetchedImage image = imageFetcher.fetch(resize(cover.url(), size), MAX_BYTES);
                return new CoverImage(image.bytes(), image.contentType(), cover.source());
            } catch (CoverFetchException e) {
                if (e.kind() != CoverFetchException.Kind.NOT_FOUND) {
                    allNotFound = false;
                }
            }
        }
        if (allNotFound) {
            throw RecognitionApiException.coverNotFound();
        }
        // 错误消息只说明尝试次数与失败类别，不带任何第三方 URL
        throw RecognitionApiException.coverUpstreamFailed("封面来源暂不可用（已尝试 " + attempts + " 个来源）");
    }

    /** size 只接受白名单值，其余一律 400（不接受任意尺寸以免被当作图片转码入口） */
    public int normalizeSize(Integer requestedSize) {
        if (requestedSize == null) {
            return DEFAULT_SIZE;
        }
        if (!ALLOWED_SIZES.contains(requestedSize)) {
            throw RecognitionApiException.invalidInput("size 仅支持 250 或 500");
        }
        return requestedSize;
    }

    /** 把上游地址里的尺寸段替换为目标尺寸；无法识别尺寸段时原样返回，不拼接猜测地址 */
    String resize(String url, int size) {
        if (url == null) {
            return null;
        }
        return SIZE_SEGMENT.matcher(url).replaceAll(size + "x" + size + "bb");
    }

    public record CoverProbe(boolean available, String source, Integer size, String reason) {
    }

    public record CoverImage(byte[] bytes, String contentType, String source) {
    }
}
