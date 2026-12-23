package com.musicbridge.lyrics;

import com.musicbridge.provider.lyrics.LyricLineDTO;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LRC 解析：格式、多时间戳、排序、无效时间戳、重复时间戳与空行。
 */
class LrcParserTest {

    @Test
    void parsesCommonTimestampFormats() {
        List<LyricLineDTO> lines = LrcParser.parse("""
                [00:00.00]第一行
                [00:12.3]短小数
                [00:13.45]两位小数
                [01:02.345]三位小数
                [01:03:50]冒号毫秒
                """);

        assertEquals(5, lines.size());
        assertEquals(0, lines.get(0).startMs());
        assertEquals(12_300, lines.get(1).startMs());
        assertEquals(13_450, lines.get(2).startMs());
        assertEquals(62_345, lines.get(3).startMs());
        assertEquals(63_500, lines.get(4).startMs());
        assertEquals(1, lines.get(0).lineNo());
        assertEquals(5, lines.get(4).lineNo());
        lines.forEach(line -> assertNull(line.endMs()));
    }

    @Test
    void expandsMultipleTimestampsAndSortsByStart() {
        List<LyricLineDTO> lines = LrcParser.parse("""
                [00:20.00]副歌
                [00:02.00][00:10.00]重复句
                [00:05.00]主歌
                """);

        assertEquals(4, lines.size());
        assertEquals(List.of(2_000, 5_000, 10_000, 20_000),
                lines.stream().map(LyricLineDTO::startMs).toList());
        assertEquals("重复句", lines.get(0).text());
        assertEquals("主歌", lines.get(1).text());
        assertEquals("重复句", lines.get(2).text());
        assertEquals("副歌", lines.get(3).text());
    }

    @Test
    void skipsBlankLinesMetadataAndInvalidTimestamps() {
        List<LyricLineDTO> lines = LrcParser.parse("""
                [ar:周杰伦]
                [ti:晴天]
                [00:01.00]
                [00:02.00]  有效行
                [00:99.00]秒数非法
                [xx:yy]格式非法
                无时间戳纯文本
                [00:03.00]

                """);

        assertEquals(1, lines.size());
        assertEquals("有效行", lines.get(0).text());
        assertEquals(2_000, lines.get(0).startMs());
    }

    @Test
    void keepsDifferentDuplicateTimestampsAndDedupesExactDuplicates() {
        List<LyricLineDTO> lines = LrcParser.parse("""
                [00:01.00]同一时刻A
                [00:01.00]同一时刻B
                [00:01.00]同一时刻A
                """);

        assertEquals(2, lines.size());
        assertEquals("同一时刻A", lines.get(0).text());
        assertEquals("同一时刻B", lines.get(1).text());
        assertEquals(1, lines.get(0).lineNo());
        assertEquals(2, lines.get(1).lineNo());
    }

    @Test
    void normalizeFiltersNonTimedAndBlankLinesAndStableSorts() {
        List<LyricLineDTO> lines = LrcParser.normalize(List.of(
                new LyricLineDTO(9, 5000, 6000, " 后 "),
                new LyricLineDTO(8, null, null, "无时间"),
                new LyricLineDTO(7, 1000, 900, "非法区间"),
                new LyricLineDTO(6, 2000, null, "   "),
                new LyricLineDTO(5, 1000, 1500, " 前 ")));

        assertEquals(2, lines.size());
        assertEquals("前", lines.get(0).text());
        assertEquals(1000, lines.get(0).startMs());
        assertEquals(Integer.valueOf(1500), lines.get(0).endMs());
        assertEquals("后", lines.get(1).text());
        assertEquals(5000, lines.get(1).startMs());
    }

    @Test
    void emptyOrNullReturnsEmpty() {
        assertTrue(LrcParser.parse(null).isEmpty());
        assertTrue(LrcParser.parse("  ").isEmpty());
        assertTrue(LrcParser.parse("no timestamps").isEmpty());
        assertTrue(LrcParser.normalize(null).isEmpty());
    }
}
