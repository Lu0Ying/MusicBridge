-- Phase 2.1：资料落库修正（占位发行标记 + external_ref 留痕列）
-- 1) `release.is_local_placeholder`：确认入库时把候选专辑名落成“本地占位发行”，
--    必须能与外部已核实的正式发行区分，不得冒充权威数据（与 work.is_local_placeholder 对齐）。
--    历史行默认 0（视为非占位），不改变既有数据语义。
-- 2) `external_ref` 补齐“四项留痕”中缺失的三列：source_record_id / source_license / retrieved_at。
--    历史行没有这些信息，保持 NULL，不补造来源与许可。

ALTER TABLE `release`
    ADD COLUMN is_local_placeholder TINYINT(1) NOT NULL DEFAULT 0 AFTER medium_format;

ALTER TABLE external_ref
    ADD COLUMN source_record_id VARCHAR(255) NULL AFTER source_provider,
    ADD COLUMN source_license VARCHAR(64) NULL AFTER source_record_id,
    ADD COLUMN retrieved_at DATETIME(3) NULL AFTER source_license;
