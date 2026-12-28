package com.musicbridge.lyrics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ChineseScriptDetectorTest {

    @Test
    void detectsTraditionalLyrics() {
        assertEquals("zh-TW", ChineseScriptDetector.detect(
                "唱歌 我閉著眼睛唱歌\n卻聽見有人唱和 怎麼會這樣呢\n我想我很快樂 發現有人聽著"));
    }

    @Test
    void detectsSimplifiedLyrics() {
        assertEquals("zh-CN", ChineseScriptDetector.detect(
                "唱歌 我闭着眼睛唱歌\n却听见有人唱和 怎么会这样呢\n我想我很快乐 发现有人听着"));
    }

    @Test
    void returnsNullWhenEvidenceIsInsufficient() {
        assertNull(ChineseScriptDetector.detect(null));
        assertNull(ChineseScriptDetector.detect(""));
        assertNull(ChineseScriptDetector.detect("你好"));
        assertNull(ChineseScriptDetector.detect("Hello world"));
    }
}
