package com.musicbridge.settings;

/**
 * 用户级设置：歌词偏好与翻译偏好。
 */
public record UserSettingRecord(String userId,
                                String lyricsLanguage,
                                boolean lyricsPreferSynced,
                                String translationProvider,
                                String translationLanguage) {

    /** 兼容 M3/M4 调用：未提供翻译偏好时使用默认值（Argos / zh-CN） */
    public UserSettingRecord(String userId, String lyricsLanguage, boolean lyricsPreferSynced) {
        this(userId, lyricsLanguage, lyricsPreferSynced, "argos", "zh-CN");
    }
}
