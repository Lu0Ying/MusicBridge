-- 产品范围清理：移除 M7 AI 原创歌词草稿的专属数据表、用户开关列与进程配置残留。
-- 向前迁移，不修改历史迁移文件；不触碰 lyrics/lyric_line、曲库、收藏、歌单、识别历史等核心数据。
DROP TABLE IF EXISTS lyrics_draft;

ALTER TABLE user_setting
    DROP COLUMN ai_lyrics_enabled;

DELETE FROM app_setting
WHERE setting_key IN ('ai_lyrics_config', 'ai_lyrics_api_key');
