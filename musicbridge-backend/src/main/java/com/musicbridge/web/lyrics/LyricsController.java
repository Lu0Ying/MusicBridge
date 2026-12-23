package com.musicbridge.web.lyrics;

import com.musicbridge.lyrics.LyricsAvailability;
import com.musicbridge.lyrics.LyricsService;
import com.musicbridge.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 歌词查询端点：只读，按当前用户曲库归属校验。
 */
@RestController
@RequestMapping(path = "/api/v1/recordings", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Lyrics", description = "歌词获取")
public class LyricsController {

    private final LyricsService service;

    public LyricsController(LyricsService service) {
        this.service = service;
    }

    @GetMapping("/{recordingId}/lyrics")
    @Operation(summary = "读取曲库歌曲的歌词（普通与时间轴）",
            description = "命中/无歌词/上游不可用均 200，通过 available 与 reason 区分；"
                    + "非当前用户曲库歌曲返回 404")
    public LyricsResponse lyrics(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recordingId,
            @RequestParam(required = false) String language,
            @RequestParam(required = false) Boolean preferSynced) {
        LyricsAvailability availability = service.get(authContext.userId(), recordingId,
                language, preferSynced);
        return LyricsResponse.from(availability);
    }
}
