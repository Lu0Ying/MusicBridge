package com.musicbridge.settings;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * 设置 JDBC 仓储。
 */
@Repository
public class JdbcSettingsRepository implements SettingsRepository {

    private final JdbcTemplate jdbcTemplate;

    public JdbcSettingsRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Optional<UserSettingRecord> findUserSetting(String userId) {
        return jdbcTemplate.query("SELECT user_id, lyrics_language, lyrics_prefer_synced, "
                        + "translation_provider, translation_language, ai_lyrics_enabled "
                        + "FROM user_setting WHERE user_id = ?",
                (rs, rowNum) -> new UserSettingRecord(
                        rs.getString("user_id"),
                        rs.getString("lyrics_language"),
                        rs.getBoolean("lyrics_prefer_synced"),
                        rs.getString("translation_provider"),
                        rs.getString("translation_language"),
                        rs.getBoolean("ai_lyrics_enabled")),
                userId).stream().findFirst();
    }

    @Override
    public void upsertUserSetting(String userId, String lyricsLanguage, boolean lyricsPreferSynced,
                                  String translationProvider, String translationLanguage) {
        // 不触碰 ai_lyrics_enabled，避免旧调用覆盖用户 AI 开关
        jdbcTemplate.update("INSERT INTO user_setting (user_id, lyrics_language, lyrics_prefer_synced, "
                        + "translation_provider, translation_language) VALUES (?, ?, ?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE lyrics_language = ?, lyrics_prefer_synced = ?, "
                        + "translation_provider = ?, translation_language = ?",
                userId, lyricsLanguage, lyricsPreferSynced ? 1 : 0, translationProvider, translationLanguage,
                lyricsLanguage, lyricsPreferSynced ? 1 : 0, translationProvider, translationLanguage);
    }

    @Override
    public void upsertUserSetting(String userId, String lyricsLanguage, boolean lyricsPreferSynced,
                                  String translationProvider, String translationLanguage,
                                  boolean aiLyricsEnabled) {
        jdbcTemplate.update("INSERT INTO user_setting (user_id, lyrics_language, lyrics_prefer_synced, "
                        + "translation_provider, translation_language, ai_lyrics_enabled) "
                        + "VALUES (?, ?, ?, ?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE lyrics_language = ?, lyrics_prefer_synced = ?, "
                        + "translation_provider = ?, translation_language = ?, ai_lyrics_enabled = ?",
                userId, lyricsLanguage, lyricsPreferSynced ? 1 : 0, translationProvider, translationLanguage,
                aiLyricsEnabled ? 1 : 0,
                lyricsLanguage, lyricsPreferSynced ? 1 : 0, translationProvider, translationLanguage,
                aiLyricsEnabled ? 1 : 0);
    }

    @Override
    public Optional<String> findAppSetting(String key) {
        return jdbcTemplate.query("SELECT setting_value FROM app_setting WHERE setting_key = ?",
                (rs, rowNum) -> rs.getString("setting_value"), key).stream().findFirst();
    }

    @Override
    public void upsertAppSetting(String key, String valueJson) {
        jdbcTemplate.update("INSERT INTO app_setting (setting_key, setting_value) VALUES (?, CAST(? AS JSON)) "
                + "ON DUPLICATE KEY UPDATE setting_value = CAST(? AS JSON)", key, valueJson, valueJson);
    }
}
