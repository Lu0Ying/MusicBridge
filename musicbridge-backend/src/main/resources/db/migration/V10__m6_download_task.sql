-- M6 下载任务：后端只保存任务状态与来源文件元数据，不保存第三方直链与本地文件路径。
-- 同一用户/歌曲/来源文件的进行中任务通过 active_key 唯一约束防止并发重复创建；
-- 任务进入终态时由应用置 NULL，允许之后重新下载同一来源。

CREATE TABLE download_task (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id VARCHAR(64) NOT NULL,
    recording_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    provider_id VARCHAR(32) NOT NULL,
    source_id VARCHAR(255) NOT NULL,
    source_key VARCHAR(255) NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    format VARCHAR(16) NOT NULL,
    mime_type VARCHAR(64) NULL,
    expected_size_bytes BIGINT NULL,
    bytes_downloaded BIGINT NOT NULL DEFAULT 0,
    total_bytes BIGINT NULL,
    license VARCHAR(128) NULL,
    license_url VARCHAR(512) NULL,
    page_url VARCHAR(512) NULL,
    status VARCHAR(16) NOT NULL,
    error_code VARCHAR(64) NULL,
    error_message VARCHAR(255) NULL,
    created_at DATETIME(3) NOT NULL,
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    active_key VARCHAR(512) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_download_task_active (active_key),
    KEY idx_download_task_user_time (user_id, created_at DESC),
    KEY idx_download_task_recording (recording_id),
    CONSTRAINT fk_download_task_recording FOREIGN KEY (recording_id) REFERENCES recording (id) ON DELETE CASCADE,
    CONSTRAINT download_task_status_chk CHECK (status IN ('READY', 'RUNNING', 'COMPLETED', 'FAILED', 'CANCELLED')),
    CONSTRAINT download_task_size_chk CHECK (
        bytes_downloaded >= 0
        AND (expected_size_bytes IS NULL OR expected_size_bytes >= 0)
        AND (total_bytes IS NULL OR total_bytes >= 0)
    )
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
