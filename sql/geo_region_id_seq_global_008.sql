-- =============================================================================
-- GEO-004：区划 ID 分配改为「全局单序列」（level=0），修正历史多号段混用下的兜底撞键风险
-- 背景（2026-12-24 实测）：
--   geo_region 内历史多套号段混用（20M/30M/40M/500M/600M 段且跨层重叠），
--   geo_region_id_seq 原有 level=2~5 各自独立的值（20M/30M/41M/546M）与数据不一致；
--   若序列行缺失，旧兜底「本层 MAX(id)+1」会算出已被其它层占用的 ID
--   （L3→600000166 已被 L4 占用；L4→600000492 已被 L2 占用）。
-- 方案：
--   统一使用 level=0 一行做全局序列（RegionIdAllocator 只读写 level=0）；
--   初值 = max(全表 geo_region + geo_region_l5 最大 id, 600,000,000) + 1；原有 level=2~5 行保留仅作历史留档；
--   每次 allocate 在事务内 UPDATE level=0 行级锁自增，天然跨层唯一，不再依赖号段/层。
-- 可重复执行（幂等）：已存在 level=0 时取 GREATEST，不回拨。
-- =============================================================================

USE platform;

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
