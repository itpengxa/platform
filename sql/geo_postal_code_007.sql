-- =============================================================================
-- 邮政编码库（GEO-003 增量）
-- 适用：MySQL 8.0+；库 platform；可重复执行（IF NOT EXISTS）
-- 说明：
--   1) 邮编与行政区划不是一对一：一个城市/区划可对应多个邮编（如美国城市 ZIP、
--      越南省级单位下辖多个坊/社各有邮编），故独立建表，不往 geo_region 加单列。
--   2) 数据由离线 ETL 灌入：scripts/geo/30_import_postal_codes.py
--      - VN：Địa Chỉ Việt 公开数据（CC BY 4.0，依据 QĐ 2334/QĐ-BKHCN 2025 新邮编），
--            按 ma_xa 对齐 geo_region VN L3 的 code，region_id / province_region_id 可直连区划树；
--      - 其他：GeoNames postal codes（CC BY 4.0），按 国家+城市名 检索，region_id 为空。
--   3) city_name_norm / province_name_norm 为应用侧归一化检索键（去音调、去空格、去行政前缀），
--      与 com.caopan.platform.geo.service.support.PostalCodeNormalizer 保持同一规则。
-- =============================================================================

USE platform;

CREATE TABLE IF NOT EXISTS geo_postal_code (
  id                 BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
  country_code       CHAR(2)       NOT NULL COMMENT '国家 ISO2',
  postal_code        VARCHAR(16)   NOT NULL COMMENT '邮政编码',
  city_name          VARCHAR(128)  NOT NULL COMMENT '城市/坊社/地名（本地名）',
  city_name_norm     VARCHAR(128)  NOT NULL COMMENT '城市名归一化检索键（小写、去音调、去空格、去行政前缀）',
  province_name      VARCHAR(128)  DEFAULT NULL COMMENT '省/州/直辖市名（本地名）',
  province_name_norm VARCHAR(128)  NOT NULL DEFAULT '' COMMENT '省名归一化检索键（无省名时为空串）',
  region_id          BIGINT        DEFAULT NULL COMMENT '命中的基层区划节点 ID（VN 为 L3 坊/社）',
  province_region_id BIGINT        DEFAULT NULL COMMENT '命中的省级区划节点 ID（VN 为 L2）',
  latitude           DECIMAL(10,7) DEFAULT NULL COMMENT '纬度（WGS84）',
  longitude          DECIMAL(10,7) DEFAULT NULL COMMENT '经度（WGS84）',
  source             VARCHAR(32)   NOT NULL COMMENT '数据来源：VN_DIACHI_2026 / GEONAMES',
  source_id          VARCHAR(64)   DEFAULT NULL COMMENT '来源记录标识（VN 为 ma_xa）',
  status             TINYINT       NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  created_at         DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at         DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_postal_record (source, country_code, postal_code, city_name_norm, province_name_norm),
  KEY idx_country_city (country_code, city_name_norm),
  KEY idx_country_province (country_code, province_name_norm),
  KEY idx_country_postal (country_code, postal_code),
  KEY idx_region (region_id),
  KEY idx_province_region (province_region_id),
  KEY idx_source (source)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='邮政编码库（国家+城市/区划 → 邮编）';
