-- =============================================================================
-- GEO-004：导入/修复/归档/绑定批次台账（与 Flyway V9__geo_import_batch.sql 等价）
-- Flyway 启用时（默认）由 V9 自动建表；手工/老流程亦可单独执行本文件（幂等）。
-- =============================================================================
USE platform;

CREATE TABLE IF NOT EXISTS geo_import_batch (
  id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '批次 ID',
  job           VARCHAR(64)  NOT NULL COMMENT '任务：postal_import/bind_postal_regions/postal_official_import/hierarchy_repair/snapshot_archive...',
  source        VARCHAR(128) DEFAULT NULL COMMENT '数据源（如 GeoNames、VN_DIACHI_2026、归档目录）',
  target        VARCHAR(128) DEFAULT NULL COMMENT '目标表/文件',
  status        VARCHAR(16)  NOT NULL DEFAULT 'RUNNING' COMMENT 'RUNNING/SUCCESS/FAILED/DRY_RUN',
  rows_read     BIGINT       NOT NULL DEFAULT 0 COMMENT '读取行数',
  rows_written  BIGINT       NOT NULL DEFAULT 0 COMMENT '写入/更新行数',
  rows_skipped  BIGINT       NOT NULL DEFAULT 0 COMMENT '跳过/重复行数',
  rows_failed   BIGINT       NOT NULL DEFAULT 0 COMMENT '失败行数',
  backup_ref    VARCHAR(512) DEFAULT NULL COMMENT '备份表/归档路径/manifest 等回溯引用',
  params_json   JSON         DEFAULT NULL COMMENT '参数快照（版本/分支/选项）',
  started_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  finished_at   DATETIME(3)  DEFAULT NULL,
  operator      VARCHAR(64)  DEFAULT NULL COMMENT '操作人（CLI/定时任务/用户名）',
  error_message VARCHAR(1024) DEFAULT NULL,
  PRIMARY KEY (id),
  KEY idx_batch_job_started (job, started_at),
  KEY idx_batch_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='数据导入/修复/归档批次台账（GEO-004）';
