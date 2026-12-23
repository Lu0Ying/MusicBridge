package com.musicbridge.web.download;

import com.musicbridge.download.DownloadTaskRecord;
import com.musicbridge.download.DownloadTaskService;
import com.musicbridge.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * 下载任务端点：创建、列表、查询、取消与受控字节流转发。
 * <p>字节流经认证端点转发给 Electron 主进程，后端不落盘；客户端不能提交任意 URL。</p>
 */
@RestController
@RequestMapping(path = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Downloads", description = "音乐文件获取任务")
public class DownloadTaskController {

    private final DownloadTaskService service;

    public DownloadTaskController(DownloadTaskService service) {
        this.service = service;
    }

    public record CreateDownloadRequest(String sourceId) {
    }

    public record ReportFailureRequest(String errorCode, String errorMessage) {
    }

    @PostMapping(path = "/recordings/{recordingId}/downloads", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "为曲库歌曲创建合法来源下载任务（相同来源进行中任务幂等复用）")
    public DownloadTaskResponse create(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recordingId,
            @RequestBody(required = false) CreateDownloadRequest request) {
        String sourceId = request == null ? null : request.sourceId();
        DownloadTaskService.CreateResult result = service.create(authContext.userId(), recordingId, sourceId);
        return DownloadTaskResponse.from(result.task(), result.deduplicated());
    }

    @GetMapping("/downloads")
    @Operation(summary = "分页读取当前用户下载任务")
    public DownloadTaskListResponse list(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @RequestParam(defaultValue = "0") Integer page,
            @RequestParam(defaultValue = "20") Integer size) {
        DownloadTaskService.TaskPage result = service.page(authContext.userId(), page, size);
        return new DownloadTaskListResponse(
                result.items().stream().map(task -> DownloadTaskResponse.from(task, false)).toList(),
                result.page(), result.size(), result.totalElements(), result.totalPages());
    }

    @GetMapping("/downloads/{taskId}")
    @Operation(summary = "查询下载任务状态与进度")
    public DownloadTaskResponse get(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String taskId) {
        return DownloadTaskResponse.from(service.get(authContext.userId(), taskId), false);
    }

    @PostMapping("/downloads/{taskId}/cancel")
    @Operation(summary = "取消未结束的下载任务")
    public DownloadTaskResponse cancel(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String taskId) {
        return DownloadTaskResponse.from(service.cancel(authContext.userId(), taskId), false);
    }

    @PostMapping(path = "/downloads/{taskId}/failure", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "桌面端回报本地保存或校验失败")
    public DownloadTaskResponse reportFailure(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String taskId,
            @RequestBody(required = false) ReportFailureRequest request) {
        DownloadTaskRecord task = service.reportFailure(authContext.userId(), taskId,
                request == null ? null : request.errorCode(),
                request == null ? null : request.errorMessage());
        return DownloadTaskResponse.from(task, false);
    }

    @GetMapping("/downloads/{taskId}/content")
    @Operation(summary = "受控转发已校验来源的音频字节流到桌面端主进程")
    public ResponseEntity<StreamingResponseBody> content(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String taskId) {
        DownloadTaskService.StreamHandle handle = service.beginStream(authContext.userId(), taskId);
        MediaType mediaType;
        try {
            mediaType = handle.mimeType() == null || handle.mimeType().isBlank()
                    ? MediaType.APPLICATION_OCTET_STREAM
                    : MediaType.parseMediaType(handle.mimeType());
        } catch (RuntimeException e) {
            mediaType = MediaType.APPLICATION_OCTET_STREAM;
        }
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .contentType(mediaType)
                .cacheControl(CacheControl.noStore())
                .header("X-MusicBridge-Download-Task", handle.taskId());
        if (handle.totalBytes() != null && handle.totalBytes() > 0) {
            builder.contentLength(handle.totalBytes());
        }
        StreamingResponseBody body = outputStream -> service.transfer(handle, outputStream);
        return builder.body(body);
    }
}
