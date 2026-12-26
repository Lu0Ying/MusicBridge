package com.musicbridge.web.library;

import com.musicbridge.preview.LibraryPreviewService;
import com.musicbridge.preview.PreviewAvailability;
import com.musicbridge.security.AuthContext;
import com.musicbridge.web.recognitions.PreviewResponse;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 曲库歌曲的试听能力端点：与候选试听返回同一契约结构。
 * <p>没有试听同样是 200 + {@code available=false} + {@code reason}；
 * 本地导入歌曲返回 {@code LOCAL_FILE_ONLY}，由桌面端改为直接播放本地文件。</p>
 */
@RestController
@RequestMapping(path = "/api/v1/library/recordings/{recordingId}",
        produces = MediaType.APPLICATION_JSON_VALUE)
public class LibraryPreviewController {

    private final LibraryPreviewService previewService;

    public LibraryPreviewController(LibraryPreviewService previewService) {
        this.previewService = previewService;
    }

    @GetMapping("/preview")
    @Operation(summary = "查询当前用户曲库歌曲的在线试听可用性",
            description = "复用候选试听的合规开关、Provider 仲裁与短期描述符；仅返回后端相对 streamUrl")
    public PreviewResponse preview(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recordingId) {
        PreviewAvailability availability = previewService.describe(authContext.userId(), recordingId);
        return PreviewResponse.from(availability);
    }
}
