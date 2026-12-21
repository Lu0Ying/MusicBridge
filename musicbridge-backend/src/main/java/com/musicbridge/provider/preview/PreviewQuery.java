package com.musicbridge.provider.preview;

import java.util.List;

/**
 * 试听查询条件：只描述"要查哪首歌"，不携带任何客户端传入的 URL。
 * <p>这样后端可以保证只向已登记的上游发起请求，不存在"客户端让后端代理任意 URL"的通道。</p>
 */
public record PreviewQuery(String title,
                           List<String> artists,
                           String album,
                           Integer durationMs,
                           String isrc) {

    public PreviewQuery {
        artists = artists == null ? List.of() : List.copyOf(artists);
    }
}
