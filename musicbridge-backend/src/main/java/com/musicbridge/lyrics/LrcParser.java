package com.musicbridge.lyrics;

import com.musicbridge.provider.lyrics.LyricLineDTO;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * LRC 时间轴解析与通用规范化：
 * <ul>
 *   <li>支持 {@code [mm:ss]}、{@code [mm:ss.xx]}、{@code [mm:ss.xxx]} 与冒号分隔毫秒；</li>
 *   <li>同一行多个时间戳展开为多行；忽略元数据标签、空文本与无效时间戳；</li>
 *   <li>按 startMs 稳定排序，重复时间戳保留多行，但完全相同的 (startMs,text) 去重；</li>
 *   <li>重排后 lineNo 从 1 递增，endMs 保持 null（由前端按下一行推导）。</li>
 * </ul>
 */
public final class LrcParser {

    private static final Pattern TIMESTAMP = Pattern.compile(
            "\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]");

    private LrcParser() {
    }

    public static List<LyricLineDTO> parse(String lrc) {
        if (lrc == null || lrc.isBlank()) {
            return List.of();
        }
        List<RawLine> raw = new ArrayList<>();
        String[] physicalLines = lrc.split("\\r?\\n");
        for (int lineIndex = 0; lineIndex < physicalLines.length; lineIndex++) {
            String line = physicalLines[lineIndex].trim();
            if (line.isEmpty() || !line.startsWith("[")) {
                continue;
            }
            List<Integer> starts = new ArrayList<>();
            int cursor = 0;
            while (cursor < line.length() && line.charAt(cursor) == '[') {
                Matcher matcher = TIMESTAMP.matcher(line);
                matcher.region(cursor, line.length());
                if (!matcher.lookingAt()) {
                    break;
                }
                Integer startMs = toMillis(matcher.group(1), matcher.group(2), matcher.group(3));
                if (startMs != null) {
                    starts.add(startMs);
                }
                cursor = matcher.end();
            }
            if (starts.isEmpty()) {
                continue;
            }
            String text = line.substring(cursor).trim();
            if (text.isEmpty()) {
                continue;
            }
            for (Integer start : starts) {
                raw.add(new RawLine(start, text, raw.size()));
            }
        }
        List<LyricLineDTO> normalized = new ArrayList<>();
        for (RawLine line : raw) {
            normalized.add(new LyricLineDTO(0, line.startMs(), null, line.text()));
        }
        return normalize(normalized);
    }

    /**
     * 统一清洗：丢弃无文本或无合法时间戳的行，稳定排序并去重，重排 lineNo。
     */
    public static List<LyricLineDTO> normalize(List<LyricLineDTO> lines) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        List<IndexedLine> indexed = new ArrayList<>();
        int index = 0;
        for (LyricLineDTO line : lines) {
            index++;
            if (line == null || line.text() == null || line.text().isBlank()) {
                continue;
            }
            if (line.startMs() == null || line.startMs() < 0) {
                continue;
            }
            if (line.endMs() != null && line.endMs() < line.startMs()) {
                continue;
            }
            indexed.add(new IndexedLine(line.startMs(), line.text().trim(), line.endMs(), index));
        }
        indexed.sort((a, b) -> {
            int byStart = Integer.compare(a.startMs(), b.startMs());
            return byStart != 0 ? byStart : Integer.compare(a.order(), b.order());
        });
        List<LyricLineDTO> result = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (IndexedLine line : indexed) {
            String key = line.startMs() + "|" + line.text();
            if (!seen.add(key)) {
                continue;
            }
            result.add(new LyricLineDTO(result.size() + 1, line.startMs(), line.endMs(), line.text()));
        }
        return result;
    }

    private static Integer toMillis(String minutesText, String secondsText, String fractionText) {
        try {
            int minutes = Integer.parseInt(minutesText);
            int seconds = Integer.parseInt(secondsText);
            if (seconds > 59) {
                return null;
            }
            int millis = 0;
            if (fractionText != null) {
                int scale = switch (fractionText.length()) {
                    case 1 -> 100;
                    case 2 -> 10;
                    default -> 1;
                };
                millis = Integer.parseInt(fractionText) * scale;
            }
            return minutes * 60_000 + seconds * 1_000 + millis;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private record RawLine(int startMs, String text, int order) {
    }

    private record IndexedLine(int startMs, String text, Integer endMs, int order) {
    }
}
