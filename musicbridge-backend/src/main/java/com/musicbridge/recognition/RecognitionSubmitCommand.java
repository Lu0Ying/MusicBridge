package com.musicbridge.recognition;

/**
 * 提交识曲任务的输入命令；字段校验与 inputType 组合规则在服务层完成。
 */
public record RecognitionSubmitCommand(
        String inputType,
        String clipId,
        String consentId,
        String fingerprint,
        Integer audioDurationSeconds,
        String languageHint) {
}
