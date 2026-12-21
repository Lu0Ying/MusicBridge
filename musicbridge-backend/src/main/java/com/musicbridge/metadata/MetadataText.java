package com.musicbridge.metadata;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

/**
 * 元数据文本归一化工具：只做"看起来是不是同一个字符串"的机械归一，
 * 不做翻译、不做繁简转换、不做模糊匹配打分。
 * <p>刻意保持可解释：标题相等 = 去掉括注/大小写/标点后完全相等；艺人相等 = 归一后互相包含。
 * 这样"标题相同但艺人不同"能被稳定判为不匹配，而不是被某个相似度阈值偶然放过。</p>
 */
public final class MetadataText {

    private static final String BRACKETED = "[（(\\[【〔][^）)\\]】〕]*[）)\\]】〕]";

    private MetadataText() {
    }

    /** 标题归一：全半角统一、小写、去掉括注（如 (Live)/(Remastered)）、去掉标点与空白 */
    public static String normalizeTitle(String value) {
        if (value == null) {
            return "";
        }
        String text = Normalizer.normalize(value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll(BRACKETED, "");
        return keepLettersAndDigits(text);
    }

    /** 名称（艺人/专辑）归一：同标题归一，但保留括注信息 */
    public static String normalizeName(String value) {
        if (value == null) {
            return "";
        }
        return keepLettersAndDigits(Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT));
    }

    /** 标题是否相同（归一后完全相等） */
    public static boolean sameTitle(String left, String right) {
        String a = normalizeTitle(left);
        String b = normalizeTitle(right);
        return !a.isEmpty() && a.equals(b);
    }

    /**
     * 艺人是否有交集：任一组合归一后互相包含即算命中。
     * <p>互相包含而不是完全相等，是为了容忍 "周杰倫" 与 "周杰倫 (Jay Chou)" 这类写法差异；
     * 但绝不接受"完全不同的人"（陈松伶 vs 周杰伦 必须判为无交集）。</p>
     */
    public static boolean artistOverlap(List<String> left, List<String> right) {
        if (left == null || right == null || left.isEmpty() || right.isEmpty()) {
            return false;
        }
        for (String a : left) {
            String normalizedA = normalizeName(a);
            if (normalizedA.isEmpty()) {
                continue;
            }
            for (String b : right) {
                String normalizedB = normalizeName(b);
                if (normalizedB.isEmpty()) {
                    continue;
                }
                if (normalizedA.contains(normalizedB) || normalizedB.contains(normalizedA)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String keepLettersAndDigits(String value) {
        StringBuilder builder = new StringBuilder(value.length());
        value.codePoints()
                .filter(Character::isLetterOrDigit)
                .forEach(builder::appendCodePoint);
        return builder.toString();
    }
}
