-- provider_call_log 持久化补全：任务关联、调用结果、调用次数与可空成本
-- 每行对应一次真实外部调用；成本未知时写 NULL，不做估算。

ALTER TABLE provider_call_log
    ADD COLUMN task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER trace_id,
    ADD COLUMN outcome VARCHAR(16) NULL AFTER capability,
    ADD COLUMN call_count INT NOT NULL DEFAULT 1 AFTER request_units;

ALTER TABLE provider_call_log
    MODIFY COLUMN estimated_cost DECIMAL(12, 6) NULL DEFAULT NULL;

ALTER TABLE provider_call_log
    ADD KEY idx_provider_call_log_task (task_id),
    ADD CONSTRAINT provider_call_log_outcome_chk
        CHECK (outcome IS NULL OR outcome IN ('SUCCESS', 'NO_MATCH', 'FAILURE', 'TIMEOUT'));
