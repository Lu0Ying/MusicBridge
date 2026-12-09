package com.musicbridge.recognition;

/**
 * 确认端点请求：只允许选择候选并可选入库。
 */
public record RecognitionConfirmCommand(String candidateId, Boolean addToLibrary) {
}
