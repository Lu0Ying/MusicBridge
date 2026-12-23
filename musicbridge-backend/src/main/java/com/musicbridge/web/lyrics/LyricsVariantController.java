package com.musicbridge.web.lyrics;

import com.musicbridge.lyrics.LyricsVariantService;
import com.musicbridge.lyrics.LyricsVariantView;
import com.musicbridge.lyrics.LyricsVariantsResult;
import com.musicbridge.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 歌词翻译/音译端点：显式触发翻译/音译，并支持只读查询已保存变体。
 */
@RestController
@RequestMapping(path = "/api/v1/recordings", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Lyrics Variants", description = "歌词翻译与音译")
public class LyricsVariantController {

    private final LyricsVariantService service;

    public LyricsVariantController(LyricsVariantService service) {
        this.service = service;
    }

    @PostMapping(path = "/{recordingId}/lyrics/translate")
    @Operation(summary = "翻译当前曲库歌曲歌词（已有同语言同 Provider 结果时直接返回缓存）")
    public LyricsVariantView translate(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recordingId,
            @RequestBody(required = false) TranslateRequest request) {
        return service.translate(authContext.userId(), recordingId,
                request == null ? null : request.targetLanguage());
    }

    @PostMapping(path = "/{recordingId}/lyrics/transliterate")
    @Operation(summary = "音译当前曲库歌曲歌词（中文拼音 / 日文罗马音）")
    public LyricsVariantView transliterate(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recordingId) {
        return service.transliterate(authContext.userId(), recordingId);
    }

    @GetMapping("/{recordingId}/lyrics/variants")
    @Operation(summary = "只读查询已保存的翻译与音译结果（不触发外部请求）")
    public LyricsVariantsResult variants(
            @RequestAttribute(AuthContext.REQUEST_ATTRIBUTE) AuthContext authContext,
            @PathVariable String recordingId,
            @RequestParam(required = false) String targetLanguage) {
        return service.variants(authContext.userId(), recordingId, targetLanguage);
    }

    public record TranslateRequest(String targetLanguage) {
    }
}
