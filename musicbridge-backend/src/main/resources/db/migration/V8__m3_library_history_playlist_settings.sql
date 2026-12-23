-- M3 本地曲库：识别历史、歌单防重复、用户设置
-- 1) recognition_history 独立于 24h 清理的 recognition_task，保存识别终态快照与正式 Recording 关联。
-- 2) playlist_item 增加 (playlist_id, recording_id) 唯一约束，避免同一歌曲重复加入同一歌单。
-- 3) user_setting 保存用户歌词偏好；app_setting 保存进程级 Provider 非密钥配置覆盖。

CREATE TABLE recognition_history (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    recognition_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) NOT NULL,
    recording_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    title VARCHAR(512) NULL,
    artists JSON NOT NULL DEFAULT (JSON_ARRAY()),
    album VARCHAR(512) NULL,
    provider_id VARCHAR(32) NULL,
    error_code VARCHAR(32) NULL,
    recognized_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uq_recognition_history_task (recognition_id),
    KEY idx_recognition_history_user_time (user_id, recognized_at DESC),
    KEY idx_recognition_history_recording (recording_id),
    CONSTRAINT fk_recognition_history_recording FOREIGN KEY (recording_id)
        REFERENCES recording (id) ON DELETE SET NULL,
    CONSTRAINT recognition_history_status_chk
        CHECK (status IN ('SUCCEEDED', 'NO_MATCH', 'FAILED'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

ALTER TABLE playlist_item
    ADD UNIQUE KEY uq_playlist_item_recording (playlist_id, recording_id);

CREATE TABLE user_setting (
    user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    lyrics_language VARCHAR(16) NOT NULL DEFAULT 'zh-CN',
    lyrics_prefer_synced TINYINT(1) NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (user_id),
    CONSTRAINT user_setting_language_chk CHECK (char_length(lyrics_language) > 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE app_setting (
    setting_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    setting_value JSON NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (setting_key)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
