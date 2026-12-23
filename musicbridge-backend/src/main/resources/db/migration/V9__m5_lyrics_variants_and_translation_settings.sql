-- M5 歌词翻译/音译：
-- 1) lyrics.source_lyrics_id 关联原文歌词行，确保翻译/音译与当前原文版本对应（旧数据保持 NULL）。
-- 2) user_setting 增加翻译 Provider 与目标语言偏好（默认 Argos / zh-CN）。

ALTER TABLE lyrics
    ADD COLUMN source_lyrics_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER recording_id;

ALTER TABLE lyrics
    ADD KEY idx_lyrics_source (recording_id, kind, source_lyrics_id);

ALTER TABLE user_setting
    ADD COLUMN translation_provider VARCHAR(32) NOT NULL DEFAULT 'argos' AFTER lyrics_prefer_synced,
    ADD COLUMN translation_language VARCHAR(16) NOT NULL DEFAULT 'zh-CN' AFTER translation_provider;
