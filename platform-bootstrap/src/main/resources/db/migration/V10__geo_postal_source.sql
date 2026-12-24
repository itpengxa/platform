-- =============================================================================
-- V10（GEO-004）：邮编数据源注册表（官方/社区来源、许可、优先级、官方化状态）
-- 官方化接入约定：新增官方源先在此登记 official=1，再用 scripts/geo/36_import_official_postal.py 导入；
-- 同国可并存多个来源，查询/审计可按 geo_postal_source.priority 判断权威优先级。
-- =============================================================================

CREATE TABLE IF NOT EXISTS geo_postal_source (
  code          VARCHAR(32)  NOT NULL COMMENT '来源编码（与 geo_postal_code.source 对应，如 VN_DIACHI_2026 / GEONAMES）',
  country_code  CHAR(2)      NOT NULL DEFAULT '*' COMMENT '适用国家 ISO2；* 表示全球通用',
  name          VARCHAR(128) NOT NULL COMMENT '数据源名称',
  source_type   VARCHAR(16)  NOT NULL DEFAULT 'COMMUNITY' COMMENT 'OFFICIAL / COMMUNITY / GEO / DERIVED',
  official      TINYINT      NOT NULL DEFAULT 0 COMMENT '是否官方权威源：1=是 0=否',
  license       VARCHAR(64)  DEFAULT NULL COMMENT '许可（如 CC BY 4.0）',
  homepage      VARCHAR(256) DEFAULT NULL COMMENT '来源主页/说明',
  priority      INT          NOT NULL DEFAULT 0 COMMENT '同国权威优先级（越大越优先）',
  enabled       TINYINT      NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  notes         VARCHAR(512) DEFAULT NULL COMMENT '版本/依据/限制说明',
  updated_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='邮编数据源注册表（GEO-004）';

INSERT INTO geo_postal_source
  (code, country_code, name, source_type, official, license, homepage, priority, enabled, notes)
VALUES
  ('VN_DIACHI_2026', 'VN', 'Địa Chỉ Việt 越南行政区划公开数据（2025 新邮编）', 'OFFICIAL', 1, 'CC BY 4.0',
   'https://github.com/HuyChuong/vietnam-administrative-units', 100, 1,
   '依据 QĐ 2334/QĐ-BKHCN 2025；3,321 坊/社 100% 覆盖；按 ma_xa 对齐 geo_region L3'),
  ('GEONAMES', '*', 'GeoNames postal codes（allCountries）', 'COMMUNITY', 0, 'CC BY 4.0',
   'https://www.geonames.org/postal-codes/', 10, 1,
   '全球兜底，非官方；覆盖 110 个启用国家且密度差异大；已排除 VN；需按官方源逐国替换')
ON DUPLICATE KEY UPDATE
  name = VALUES(name), source_type = VALUES(source_type), official = VALUES(official),
  license = VALUES(license), homepage = VALUES(homepage), priority = VALUES(priority),
  notes = VALUES(notes);
