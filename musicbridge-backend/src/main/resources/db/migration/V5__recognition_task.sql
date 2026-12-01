-- Phase 1.3：识曲任务与候选结果
-- 冻结契约见 research/musicbridge-phase1/RECOGNITIONS_CONTRACT.md 第九节
-- 说明：指纹原文不落库，只保留 sha256 用于去重与缓存键。

CREATE TABLE recognition_task (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    input_type VARCHAR(24) NOT NULL,
    clip_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    consent_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    -- 仅指纹路径：去重与缓存键，不存指纹原文
    fingerprint_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    dedupe_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    -- 语言提示：仅 Provider 支持时透传，最长 16 字符
    language_hint VARCHAR(16) NULL,
    -- 仅 PENDING/RUNNING 为 1，终态置 NULL；MySQL 唯一索引允许多行 NULL
    active_marker TINYINT NULL,
    status VARCHAR(16) NOT NULL,
    provider_id VARCHAR(32) NULL,
    candidate_count INT NOT NULL DEFAULT 0,
    error_code VARCHAR(32) NULL,
    error_message VARCHAR(255) NULL,
    external_calls INT NOT NULL DEFAULT 0,
    switches INT NOT NULL DEFAULT 0,
    trace_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    requested_at DATETIME(3) NOT NULL,
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    expires_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_recognition_active (user_id, dedupe_key, active_marker),
    KEY idx_recognition_user_time (user_id, requested_at DESC),
    KEY idx_recognition_status_time (status, requested_at),
    KEY idx_recognition_expires (expires_at),
    CONSTRAINT recognition_input_type_chk CHECK (input_type IN ('RAW_AUDIO', 'AUDIO_FINGERPRINT')),
    CONSTRAINT recognition_status_chk
        CHECK (status IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'NO_MATCH', 'FAILED', 'CANCELLED')),
    CONSTRAINT recognition_active_marker_chk CHECK (active_marker IS NULL OR active_marker = 1),
    CONSTRAINT recognition_candidate_count_chk CHECK (candidate_count >= 0),
    CONSTRAINT recognition_budget_chk CHECK (external_calls >= 0 AND switches >= 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE recognition_candidate (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    -- 返回顺序，同一任务内唯一
    seq SMALLINT NOT NULL,
    title VARCHAR(512) NOT NULL,
    artists JSON NOT NULL DEFAULT (JSON_ARRAY()),
    album VARCHAR(512) NULL,
    duration_ms INT NULL,
    -- 仅候选给出的发行日期提示，不是权威发行日期
    candidate_release_hint DATE NULL,
    -- 不设硬阈值、不隐藏低分候选
    confidence DECIMAL(4, 3) NULL,
    external_ids JSON NOT NULL DEFAULT (JSON_OBJECT()),
    -- 确认后关联 Recording；未确认为空
    recording_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_recognition_candidate_seq (task_id, seq),
    KEY idx_recognition_candidate_task (task_id),
    KEY idx_recognition_candidate_recording (recording_id),
    CONSTRAINT fk_recognition_candidate_task FOREIGN KEY (task_id)
        REFERENCES recognition_task (id) ON DELETE CASCADE,
    CONSTRAINT fk_recognition_candidate_recording FOREIGN KEY (recording_id)
        REFERENCES recording (id) ON DELETE SET NULL,
    CONSTRAINT recognition_candidate_seq_chk CHECK (seq >= 0),
    CONSTRAINT recognition_candidate_duration_chk CHECK (duration_ms IS NULL OR duration_ms >= 0),
    CONSTRAINT recognition_confidence_chk CHECK (confidence IS NULL OR (confidence >= 0 AND confidence <= 1))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
