package com.musicbridge.provider.argos;

import java.util.List;

/**
 * Argos Translate 本地侧车客户端：检查语言模型、批量逐行翻译。
 */
public interface ArgosTranslateClient {

    ArgosModelStatus status(String sourceLanguage, String targetLanguage);

    List<String> translate(List<String> lines, String sourceLanguage, String targetLanguage);
}
