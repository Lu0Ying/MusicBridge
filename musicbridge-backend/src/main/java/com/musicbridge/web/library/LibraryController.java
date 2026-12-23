package com.musicbridge.web.library;

import com.musicbridge.library.LibraryPage;
import com.musicbridge.library.LibraryService;
import com.musicbridge.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 音乐库只读端点：只返回认证用户的 user_library，不提供搜索/筛选/编辑/删除。
 */
@RestController
@RequestMapping(path = "/api/v1/library", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Library", description = "音乐库读取")
public class LibraryController {

    private final LibraryService service;

    public LibraryController(LibraryService service) {
        this.service = service;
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
