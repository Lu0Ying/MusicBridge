package com.musicbridge.web.library;

import com.musicbridge.library.LibraryEntry;
import com.musicbridge.library.LibraryPage;
import com.musicbridge.library.LibraryService;
import com.musicbridge.library.LocalImportCommand;
import com.musicbridge.library.LocalImportService;
import com.musicbridge.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 音乐库端点：读取认证用户的 user_library，支持把桌面端本地导入的歌曲落为正式曲库条目，
 * 并支持将歌曲移出当前用户曲库。不提供搜索或编辑；本地文件路径不进入本控制器。
 */
@RestController
@RequestMapping(path = "/api/v1/library", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Library", description = "音乐库读取")
public class LibraryController {

    private final LibraryService service;
    private final LocalImportService localImportService;

    public LibraryController(LibraryService service, LocalImportService localImportService) {
        this.service = service;
        this.localImportService = localImportService;
    }

    @GetMapping("/recordings")
    @Operation(summary = "分页读取当前用户曲库中的 Recording（含四层关联）")
    public LibraryRecordingsResponse recordings(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @RequestParam(defaultValue = "0") Integer page,
            @RequestParam(defaultValue = "20") Integer size) {
        LibraryPage libraryPage = service.page(authContext.userId(), page, size);
        return LibraryRecordingsResponse.from(libraryPage);
    }

    @GetMapping("/favorites")
    @Operation(summary = "分页读取当前用户收藏列表")
    public LibraryRecordingsResponse favorites(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @RequestParam(defaultValue = "0") Integer page,
            @RequestParam(defaultValue = "20") Integer size) {
        LibraryPage libraryPage = service.favorites(authContext.userId(), page, size);
        return LibraryRecordingsResponse.from(libraryPage);
    }

    @PutMapping("/recordings/{recordingId}/favorite")
    @Operation(summary = "收藏当前用户曲库中的歌曲（幂等）")
    public FavoriteResponse favorite(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recordingId) {
        boolean favorite = service.updateFavorite(authContext.userId(), recordingId, true);
        return new FavoriteResponse(recordingId, favorite);
    }

    @DeleteMapping("/recordings/{recordingId}/favorite")
    @Operation(summary = "取消收藏当前用户曲库中的歌曲（保留曲库条目，幂等）")
    public FavoriteResponse unfavorite(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recordingId) {
        boolean favorite = service.updateFavorite(authContext.userId(), recordingId, false);
        return new FavoriteResponse(recordingId, favorite);
    }

    @PostMapping(path = "/recordings/import", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "将本地音乐导入当前用户曲库",
            description = "接收桌面端读取到的标题、艺人、专辑与时长，创建本地占位曲库记录；"
                    + "不接收本地路径、不伪造外部标识；重复导入去重由桌面端本地索引负责")
    public ResponseEntity<LibraryRecordingItem> importLocal(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @RequestBody(required = false) LocalImportRequest request) {
        LocalImportCommand command = request == null
                ? null
                : new LocalImportCommand(request.title(), request.artists(), request.album(),
                request.durationMs());
        LibraryEntry entry = localImportService.importLocal(authContext.userId(), command);
        return ResponseEntity.status(HttpStatus.CREATED).body(LibraryRecordingItem.from(entry));
    }

    @DeleteMapping("/recordings/{recordingId}")
    @Operation(summary = "将歌曲移出当前用户曲库",
            description = "仅删除当前用户的曲库归属，并同步清理该用户歌单中的对应条目与网页上下文关联；"
                    + "不删除曲库目录数据与用户本机音频文件")
    public ResponseEntity<Void> remove(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recordingId) {
        service.remove(authContext.userId(), recordingId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/recordings/{recordingId}")
    @Operation(summary = "读取当前用户曲库中单条 Recording 的完整关联",
            description = "只返回认证用户自己的曲目；不存在或不属于该用户统一 404；"
                    + "无关联发行时 releaseTrack/release 为 null")
    public LibraryRecordingItem recordingDetail(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recordingId) {
        return LibraryRecordingItem.from(service.detail(authContext.userId(), recordingId));
    }
}
