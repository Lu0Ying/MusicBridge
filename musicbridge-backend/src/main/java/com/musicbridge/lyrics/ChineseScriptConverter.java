package com.musicbridge.lyrics;

import java.util.HashMap;
import java.util.Map;

/**
 * 繁体中文 → 简体中文的本地确定性字形转换（纯函数，零外部依赖）。
 * <p>DeepL 的 {@code ZH → ZH-HANS} 会原样返回繁体文本，因此繁简转换不能依赖在线翻译服务。
 * 本类按常用繁简互斥字对逐字转换，并保留「著名/著作/著者」等仍应使用「著」的词。</p>
 */
public final class ChineseScriptConverter {

    private static final String TRADITIONAL =
            "閉聽見卻說時會讓淚愛過來風雲夢還這點無與為們頌聲亂捨顛懷純脈溫靈視靜認願頭個幾麼樣"
            + "開關間問東車馬鳥魚書話語讀寫買賣錢鐵鐘針線織紅綠藍黃萬舉舊燈燭麗龍鳳龜貝頁飛養館樓"
            + "樹葉蟲蟻獸雞鳴鴨鵝財貨貴賤貸質賬資賞賜贊贈贏贖樂現條輕長氣體導報達傳圓園圖團場塊"
            + "堅處備復夾奪發淺臉頰熱顫適澀單對當著裡裏於";
    private static final String SIMPLIFIED =
            "闭听见却说时会让泪爱过来风云梦还这点无与为们颂声乱舍颠怀纯脉温灵视静认愿头个几么样"
            + "开关间问东车马鸟鱼书话语读写买卖钱铁钟针线织红绿蓝黄万举旧灯烛丽龙凤龟贝页飞养馆楼"
            + "树叶虫蚁兽鸡鸣鸭鹅财货贵贱贷质账资赏赐赞赠赢赎乐现条轻长气体导报达传圆园图团场块"
            + "坚处备复夹夺发浅脸颊热颤适涩单对当着里里于";
    private static final Map<Character, Character> MAPPING = buildMapping();
    private static final String[] KEEP_ZHU_PREFIXES = {"著名", "著作", "著者", "原著", "名著"};
    private static final char MARKER = '\u0001';

    private ChineseScriptConverter() {
    }

    private static Map<Character, Character> buildMapping() {
        if (TRADITIONAL.length() != SIMPLIFIED.length()) {
            throw new IllegalStateException("繁简字对长度不一致");
        }
        Map<Character, Character> map = new HashMap<>();
        for (int i = 0; i < TRADITIONAL.length(); i++) {
            map.put(TRADITIONAL.charAt(i), SIMPLIFIED.charAt(i));
        }
        return Map.copyOf(map);
    }

    /** 将繁体歌词行转为简体；无对应字形映射的字符保持原样。 */
    public static String toSimplified(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String protectedText = text;
        for (String phrase : KEEP_ZHU_PREFIXES) {
            protectedText = protectedText.replace(phrase, phrase.replace("著", String.valueOf(MARKER)));
        }
        StringBuilder out = new StringBuilder(protectedText.length());
        for (int i = 0; i < protectedText.length(); i++) {
            char c = protectedText.charAt(i);
            out.append(c == MARKER ? '著' : MAPPING.getOrDefault(c, c));
        }
        return out.toString();
    }
}
