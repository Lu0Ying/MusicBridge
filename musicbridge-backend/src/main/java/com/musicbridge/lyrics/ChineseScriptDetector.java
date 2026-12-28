package com.musicbridge.lyrics;

/**
 * 中文简繁字形检测（纯函数，确定性规则）。
 * <p>lrclib 等歌词源不返回 {@code language} 字段，仅凭设置里的语言标签会把繁体原文误标为简体，
 * 进而在「同语言」判定时错误短路繁简互译。本类按高度区分的常用简繁字对做统计判定，
 * 证据不足时返回 {@code null}，由调用方沿用既有语言标签。</p>
 */
public final class ChineseScriptDetector {

    private static final String TRADITIONAL = "閉聽見卻說時會讓淚愛過來風雲夢還這點無與為們頌聲亂捨顛懷純脈溫靈視靜認願頭個幾麼樣開關間問東車馬鳥魚書話語讀寫買賣錢鐵鐘針線織紅綠藍黃萬舉舊燈燭麗龍鳳龜貝頁飛養館樓梯樹葉蟲蟻獸雞鳴鴨鵝財貨貴賤貸質賬資賞賜贊贈贏贖樂現條輕長氣體導報達傳圓園圖團場塊堅增處備復夾奪";
    private static final String SIMPLIFIED = "闭听见却说时会让泪爱过来风云梦还这点无与为们颂声乱舍颠怀纯脉温灵视静认愿头个几么样开关间问东车马鸟鱼书话语读写买卖钱铁钟针线织红绿蓝黄万举旧灯烛丽龙凤龟贝页飞养馆楼梯树叶虫蚁兽鸡鸣鸭鹅财货贵贱贷质账资赏赐赞赠赢赎乐现条轻长气体导报达传圆园图团场块坚增处备复夹夺";

    private ChineseScriptDetector() {
    }

    /** 返回 {@code zh-TW}（繁体）、{@code zh-CN}（简体），证据不足返回 {@code null}。 */
    public static String detect(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        int traditional = 0;
        int simplified = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (TRADITIONAL.indexOf(c) >= 0) {
                traditional++;
            } else if (SIMPLIFIED.indexOf(c) >= 0) {
                simplified++;
            }
        }
        if (traditional >= 2 && traditional > simplified * 2) {
            return "zh-TW";
        }
        if (simplified >= 2 && simplified > traditional * 2) {
            return "zh-CN";
        }
        return null;
    }
}
