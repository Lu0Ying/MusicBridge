package com.musicbridge.provider.argos;

/**
 * Argos 语言模型可用性检查结果。
 */
public record ArgosModelStatus(boolean available, String reason, String detail) {

    public static ArgosModelStatus ok() {
        return new ArgosModelStatus(true, null, "ok");
    }

    public static ArgosModelStatus unavailable(String reason, String detail) {
        return new ArgosModelStatus(false, reason, detail);
    }
}
