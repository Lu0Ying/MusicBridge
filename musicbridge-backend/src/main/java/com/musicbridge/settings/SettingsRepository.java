package com.musicbridge.settings;

import java.util.Optional;

/**
 * 设置持久化：用户级歌词/翻译偏好与进程级 Provider 非密钥配置覆盖。
 */
public interface SettingsRepository {

    Optional<UserSettingRecord> findUserSetting(String userId);

    void upsertUserSetting(String userId, String lyricsLanguage, boolean lyricsPreferSynced,
                           String translationProvider, String translationLanguage);

    default void upsertUserSetting(String userId, String lyricsLanguage, boolean lyricsPreferSynced) {
        upsertUserSetting(userId, lyricsLanguage, lyricsPreferSynced, "argos", "zh-CN");
    }

    Optional<String> findAppSetting(String key);

    void upsertAppSetting(String key, String valueJson);
}
