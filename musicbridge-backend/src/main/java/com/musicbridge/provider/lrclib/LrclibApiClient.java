package com.musicbridge.provider.lrclib;

import java.util.List;

/**
 * LRCLIB 只读客户端：按歌曲信息搜索候选歌词。
 */
public interface LrclibApiClient {

    List<LrclibLyrics> search(String trackName, String artistName, String albumName);
}
