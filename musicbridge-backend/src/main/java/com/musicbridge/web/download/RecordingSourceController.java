package com.musicbridge.web.download;

import com.musicbridge.download.RecordingSourceService;
import com.musicbridge.download.RecordingSourcesResult;
import com.musicbridge.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 曲库歌曲来源查询：只返回来源能力与自签 sourceId，不下发第三方直链。
 */
@RestController
@RequestMapping(path = "/api/v1/recordings/{recordingId}/sources", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Sources", description = "歌曲合法获取来源")
public class RecordingSourceController {

    private final RecordingSourceService service;

    public RecordingSourceController(RecordingSourceService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(summary = "查询当前用户曲库歌曲的试听/购买/完整下载/本地文件能力与可用下载来源")
    public RecordingSourcesResponse sources(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recordingId) {
        RecordingSourcesResult result = service.sources(authContext.userId(), recordingId);
        List<RecordingSourcesResponse.DownloadSourceResponse> sources = result.downloadSources().stream()
                .map(source -> new RecordingSourcesResponse.DownloadSourceResponse(
                        source.sourceId(), source.providerId(), source.providerName(), source.capability(),
                        source.title(), source.artists(), source.album(), source.fileName(), source.format(),
                        source.mimeType(), source.sizeBytes(), source.quality(), source.license(),
                        source.licenseUrl(), source.pageUrl()))
                .toList();
        List<RecordingSourcesResponse.SourceCapabilityResponse> capabilities = result.capabilities().stream()
                .map(item -> new RecordingSourcesResponse.SourceCapabilityResponse(
                        item.capability(), item.available(), item.reason(), item.detail(), item.url(),
                        item.error()))
                .toList();
        com.musicbridge.error.UserError error = result.downloadAvailable()
                || result.downloadUnavailableReason() == null ? null
                : com.musicbridge.error.UserError.fromCode(result.downloadUnavailableReason(),
                result.downloadUnavailableDetail(), "download", null);
        return new RecordingSourcesResponse(result.recordingId(), result.downloadAvailable(),
                result.downloadUnavailableReason(), result.downloadUnavailableDetail(),
                result.retryAfterSeconds(), sources, capabilities, error);
    }
}
