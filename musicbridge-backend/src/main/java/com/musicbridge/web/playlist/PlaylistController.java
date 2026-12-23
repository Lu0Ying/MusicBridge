package com.musicbridge.web.playlist;

import com.musicbridge.library.LibraryEntry;
import com.musicbridge.library.LibraryRecordingRow;
import com.musicbridge.playlist.PlaylistItemSong;
import com.musicbridge.playlist.PlaylistItemsPage;
import com.musicbridge.playlist.PlaylistRecord;
import com.musicbridge.playlist.PlaylistService;
import com.musicbridge.security.AuthContext;
import com.musicbridge.web.library.LibraryRecordingItem;
import com.musicbridge.web.library.RecordingView;
import com.musicbridge.web.library.ReleaseTrackView;
import com.musicbridge.web.library.ReleaseView;
import com.musicbridge.web.library.WorkView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * 简单歌单端点：歌单 CRUD 与歌曲增删查；只操作认证用户自己的数据。
 */
@RestController
@RequestMapping(path = "/api/v1/playlists", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Playlists", description = "简单歌单管理")
public class PlaylistController {

    private final PlaylistService service;

    public PlaylistController(PlaylistService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(summary = "查询当前用户歌单列表")
    public PlaylistListResponse list(@RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext) {
        return new PlaylistListResponse(service.list(authContext.userId()).stream()
                .map(PlaylistSummary::from).toList());
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "创建歌单")
    public ResponseEntity<PlaylistSummary> create(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @RequestBody PlaylistTitleRequest request) {
        PlaylistRecord created = service.create(authContext.userId(), request == null ? null : request.title());
        return ResponseEntity.status(HttpStatus.CREATED).body(PlaylistSummary.from(created));
    }

    @PatchMapping(path = "/{playlistId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "重命名歌单")
    public PlaylistSummary rename(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String playlistId,
            @RequestBody PlaylistTitleRequest request) {
        return PlaylistSummary.from(service.rename(authContext.userId(), playlistId,
                request == null ? null : request.title()));
    }

    @DeleteMapping("/{playlistId}")
    @Operation(summary = "删除歌单（仅删除歌单与关联，不删除歌曲）")
    public ResponseEntity<Void> delete(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String playlistId) {
        service.delete(authContext.userId(), playlistId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{playlistId}/items")
    @Operation(summary = "分页查询歌单内歌曲")
    public PlaylistItemsResponse items(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String playlistId,
            @RequestParam(defaultValue = "0") Integer page,
            @RequestParam(defaultValue = "50") Integer size) {
        return PlaylistItemsResponse.from(service.items(authContext.userId(), playlistId, page, size));
    }

    @PostMapping(path = "/{playlistId}/items", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "添加曲库歌曲到歌单（重复添加幂等）")
    public PlaylistItemAddResponse addItem(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String playlistId,
            @RequestBody PlaylistItemRequest request) {
        PlaylistService.AddItemResult result = service.addItem(authContext.userId(), playlistId,
                request == null ? null : request.recordingId());
        return new PlaylistItemAddResponse(result.playlistItemId(), result.recordingId(), result.added());
    }

    @DeleteMapping("/{playlistId}/items/{recordingId}")
    @Operation(summary = "从歌单移除歌曲（不影响曲库与收藏）")
    public ResponseEntity<Void> removeItem(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String playlistId,
            @PathVariable String recordingId) {
        service.removeItem(authContext.userId(), playlistId, recordingId);
        return ResponseEntity.noContent().build();
    }

    public record PlaylistTitleRequest(String title) {
    }

    public record PlaylistItemRequest(String recordingId) {
    }

    public record PlaylistSummary(String playlistId, String title, int itemCount,
                                  Instant createdAt, Instant updatedAt) {

        static PlaylistSummary from(PlaylistRecord record) {
            return new PlaylistSummary(record.id(), record.title(), record.itemCount(),
                    record.createdAt(), record.updatedAt());
        }
    }

    public record PlaylistListResponse(List<PlaylistSummary> items) {
    }

    public record PlaylistItemAddResponse(String playlistItemId, String recordingId, boolean added) {
    }

    public record PlaylistItemView(String playlistItemId, Instant addedAt, String sortKey,
                                   boolean favorite, String source,
                                   RecordingView recording, WorkView work,
                                   ReleaseTrackView releaseTrack, ReleaseView release) {

        static PlaylistItemView from(PlaylistItemSong song) {
            LibraryEntry entry = song.entry();
            LibraryRecordingRow row = entry.row();
            LibraryRecordingItem item = LibraryRecordingItem.from(entry);
            return new PlaylistItemView(song.playlistItemId(), song.addedAt(), song.sortKey(),
                    item.favorite(), item.source(), item.recording(), item.work(),
                    item.releaseTrack(), item.release());
        }
    }

    public record PlaylistItemsResponse(String playlistId, String title, List<PlaylistItemView> items,
                                        int page, int size, long totalElements, int totalPages) {

        static PlaylistItemsResponse from(PlaylistItemsPage page) {
            return new PlaylistItemsResponse(page.playlist().id(), page.playlist().title(),
                    page.items().stream().map(PlaylistItemView::from).toList(),
                    page.page(), page.size(), page.totalElements(), page.totalPages());
        }
    }
}
