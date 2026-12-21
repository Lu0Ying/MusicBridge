package com.musicbridge.provider.musicbrainz;

import java.util.List;

/**
 * MusicBrainz 只读客户端：只做 HTTP + JSON 解析，不做匹配判定、不重试、不写日志明细。
 * <p>HTTP 错误一律归一为 {@code ProviderException} 抛出，由 ProviderManager 决定重试/切换/熔断；
 * 查询成功但没有结果时返回 null。</p>
 * <p>注意：MusicBrainz 按 IP 限流约 1 req/s，超限会返回 503 全量拒绝，
 * 因此本客户端每个方法只发一次请求，绝不在内部批量补全。</p>
 */
public interface MusicBrainzApiClient {

    /** 按 MusicBrainz recording MBID 直查（含 isrcs 与 releases） */
    MusicBrainzRecording fetchRecordingByMbid(String mbid);

    /** 按 ISRC 精确查询录音 */
    MusicBrainzRecording searchRecordingByIsrc(String isrc);

    /** 按标题 + 艺人检索录音（首位结果不保证正确，匹配判定交由融合层） */
    MusicBrainzRecording searchRecording(String title, List<String> artists);
}
