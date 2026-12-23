-- M7 AI 原创歌词草稿：
-- 1) user_setting 增加每用户歌词生成开关，默认关闭，后端强制校验；
-- 2) lyrics_draft 独立于 M4/M5 lyrics/lyric_line，仅保存原创 AI 草稿，不写入原始歌词、翻译或音译。

ALTER TABLE user_setting
    ADD COLUMN ai_lyrics_enabled TINYINT(1) NOT NULL DEFAULT 0 AFTER translation_language;

CREATE TABLE lyrics_draft (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id VARCHAR(64) NOT NULL,
    recording_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    draft_type VARCHAR(16) NOT NULL DEFAULT 'AI_DRAFT',
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    content TEXT NOT NULL,
    target_language VARCHAR(16) NOT NULL,
    provider_id VARCHAR(32) NOT NULL,
    model VARCHAR(128) NULL,
    theme VARCHAR(500) NOT NULL,
    mood VARCHAR(200) NULL,
    style VARCHAR(200) NULL,
    structure VARCHAR(200) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_lyrics_draft_user_time (user_id, created_at DESC),
    KEY idx_lyrics_draft_recording (recording_id),
    CONSTRAINT fk_lyrics_draft_recording FOREIGN KEY (recording_id)
        REFERENCES recording (id) ON DELETE SET NULL,
    CONSTRAINT lyrics_draft_type_chk CHECK (draft_type = 'AI_DRAFT'),
    CONSTRAINT lyrics_draft_status_chk CHECK (status IN ('DRAFT', 'EDITED')),
    CONSTRAINT lyrics_draft_content_chk CHECK (char_length(trim(content)) > 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
