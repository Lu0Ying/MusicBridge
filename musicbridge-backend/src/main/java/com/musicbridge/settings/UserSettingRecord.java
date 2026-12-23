package com.musicbridge.settings;

/**
 * 用户级设置：当前 M3 仅包含歌词偏好。
 */
public record UserSettingRecord(String userId, String lyricsLanguage, boolean lyricsPreferSynced) {
}
