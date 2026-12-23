package com.musicbridge.provider.deepl;

import java.util.List;

/**
 * DeepL 在线翻译客户端：按行输入/输出，不暴露密钥。
 */
public interface DeeplApiClient {

    List<String> translate(List<String> lines, String sourceLanguage, String targetLanguage);
}
