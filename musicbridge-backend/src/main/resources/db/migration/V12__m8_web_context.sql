-- M8 浏览器扩展网页上下文：与 Recording 分开建模，通过可空 recording_id 关联，
-- 不修改 recording/lyrics 等既有业务表，也不把网页标题写入歌曲元数据。
-- UNIQUE (user_id, client_context_id) 用于扩展重复发送时的幂等去重。

CREATE TABLE web_context (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    client_context_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    page_title VARCHAR(512) NOT NULL,
    page_url VARCHAR(2048) NOT NULL,
    page_origin VARCHAR(255) NOT NULL,
    video_title VARCHAR(512) NULL,
    playback_position_ms INT NULL,
    captured_at DATETIME(3) NOT NULL,
    recording_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uq_web_context_client (user_id, client_context_id),
    KEY idx_web_context_user_time (user_id, captured_at DESC),
    KEY idx_web_context_recording (recording_id),
    CONSTRAINT fk_web_context_recording FOREIGN KEY (recording_id)
        REFERENCES recording (id) ON DELETE SET NULL,
    CONSTRAINT web_context_playback_chk
        CHECK (playback_position_ms IS NULL OR playback_position_ms >= 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
