package com.musicbridge.provider.itunes;

import java.util.List;

/**
 * iTunes Search API 只读客户端。
 * <p>地区必须由调用方显式传入：单地区返回 0 条不代表歌曲不存在（实测 {@code country=cn}
 * 对同一查询返回 0 条），因此地区回退是调用方的职责，不是客户端静默改写的职责。</p>
 */
public interface ItunesApiClient {

    List<ItunesTrack> search(String term, String country, int limit);
}
