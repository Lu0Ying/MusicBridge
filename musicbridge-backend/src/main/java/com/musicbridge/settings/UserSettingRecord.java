package com.musicbridge.settings;

/**
 * 用户级设置：歌词偏好、翻译偏好与 M7 AI 歌词草稿开关（默认关闭）。
 */
public record UserSettingRecord(String userId,
                                String lyricsLanguage,
                                boolean lyricsPreferSynced,
                                String translationProvider,
                                String translationLanguage,
                                boolean aiLyricsEnabled) {

    /** 兼容 M3/M4 调用：未提供翻译偏好时使用默认值（Argos / zh-CN） */
    public UserSettingRecord(String userId, String lyricsLanguage, boolean lyricsPreferSynced) {
        this(userId, lyricsLanguage, lyricsPreferSynced, "argos", "zh-CN", false);
    }

    /** 兼容 M5 调用：AI 歌词草稿默认关闭 */
    public UserSettingRecord(String userId, String lyricsLanguage, boolean lyricsPreferSynced,
                             String translationProvider, String translationLanguage) {
        this(userId, lyricsLanguage, lyricsPreferSynced, translationProvider, translationLanguage, false);
    }
}
