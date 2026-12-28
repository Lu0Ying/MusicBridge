package com.musicbridge.lyrics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ChineseScriptConverterTest {

    @Test
    void convertsTraditionalLyricsToSimplified() {
        assertEquals("唱歌 我闭着眼睛唱歌", ChineseScriptConverter.toSimplified("唱歌 我閉著眼睛唱歌"));
        assertEquals("却听见有人唱和 怎么会这样呢",
                ChineseScriptConverter.toSimplified("卻聽見有人唱和 怎麼會這樣呢"));
        assertEquals("我想我很快乐 发现有人听着",
                ChineseScriptConverter.toSimplified("我想我很快樂 發現有人聽著"));
        assertEquals("可能我 陪伴过你的青春",
                ChineseScriptConverter.toSimplified("可能我 陪伴過你的青春"));
        assertEquals("而我们 凝视着彼此的真",
                ChineseScriptConverter.toSimplified("而我們 凝視著彼此的真"));
    }

    @Test
    void keepsZhuInWordsThatRequireTraditionalCharacter() {
        assertEquals("著名歌手", ChineseScriptConverter.toSimplified("著名歌手"));
        assertEquals("他着迷于唱着歌", ChineseScriptConverter.toSimplified("他著迷於唱著歌"));
    }

    @Test
    void handlesNullAndEmpty() {
        assertNull(ChineseScriptConverter.toSimplified(null));
        assertEquals("", ChineseScriptConverter.toSimplified(""));
    }
}
