-- =============================================================================
-- V9（Flyway 基线 8 = 001~008 手工 SQL）：导入/修复/绑定批次台账 + 全局 ID 序列兜底
-- 说明：幂等；已有库（本机 2026-12-25 前）由 Flyway baseline-on-migrate=8 后执行本迁移。
-- =============================================================================

-- 区划 ID 全局序列（level=0；fresh 库若未跑 008 手工脚本在此补齐；空库初值 600,000,001 避免与 L1/历史号段冲突）
CREATE TABLE IF NOT EXISTS geo_region_id_seq (
  level       TINYINT  NOT NULL COMMENT '序列键：0=全局（各层级共用）；2~5 为历史 per-level 留档，不再用于分配',
  next_id     BIGINT   NOT NULL COMMENT '下一个待分配 ID',
  updated_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (level)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='区划 ID 全局序列（行级锁分配）';

INSERT INTO geo_region_id_seq (level, next_id)
SELECT 0,
       CAST(GREATEST(
         COALESCE((SELECT MAX(id) FROM geo_region), 0),
         COALESCE((SELECT MAX(id) FROM geo_region_l5), 0),
         600000000
       ) AS SIGNED) + 1
ON DUPLICATE KEY UPDATE next_id = GREATEST(next_id, VALUES(next_id));

-- 数据导入/修复/归档/绑定批次台账（GEO-004）：脚本每次 --apply 记录一行，供审计与回溯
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
