-- platform geo module schema
-- GEO-001 | MySQL 8.0+
-- 仅业务查询表；数据由离线脚本灌入

CREATE DATABASE IF NOT EXISTS platform DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE platform;

-- ----------------------------
-- 国家扩展信息表
-- ----------------------------
DROP TABLE IF EXISTS geo_country;
CREATE TABLE geo_country (
  id            BIGINT       NOT NULL COMMENT '主键，与 geo_region 国家节点 id 一致',
  iso2          CHAR(2)      NOT NULL COMMENT 'ISO 3166-1 alpha-2',
  iso3          CHAR(3)      NOT NULL COMMENT 'ISO 3166-1 alpha-3',
  name          VARCHAR(128) NOT NULL COMMENT '本地名（缺省展示）',
  name_en       VARCHAR(128) DEFAULT NULL COMMENT '英文名',
  name_ch       VARCHAR(128) DEFAULT NULL COMMENT '中文名',
  icon_base64   MEDIUMTEXT   DEFAULT NULL COMMENT '国家图标 Base64',
  phone_code    VARCHAR(16)  DEFAULT NULL COMMENT '国际区号',
  currency_code CHAR(3)      DEFAULT NULL COMMENT '货币码',
  max_level     TINYINT      NOT NULL DEFAULT 3 COMMENT '该国最深层级 3/4/5',
  status        TINYINT      NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  sort          INT          NOT NULL DEFAULT 0 COMMENT '排序',
  created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_iso2 (iso2),
  KEY idx_status_sort (status, sort)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='国家扩展信息';

-- ----------------------------
-- 行政区划树表（含国家节点）
-- ----------------------------
DROP TABLE IF EXISTS geo_region;
CREATE TABLE geo_region (
  id            BIGINT        NOT NULL COMMENT '主键',
  parent_id     BIGINT        NOT NULL DEFAULT 0 COMMENT '父节点，国家为 0',
  country_code  CHAR(2)       NOT NULL COMMENT '所属国家 ISO2',
  name          VARCHAR(256)  NOT NULL COMMENT '本地名（缺省展示）',
  name_en       VARCHAR(256)  DEFAULT NULL COMMENT '英文名',
  name_ch       VARCHAR(256)  DEFAULT NULL COMMENT '中文名',
  code          VARCHAR(64)   DEFAULT NULL COMMENT '行政编码',
  level         TINYINT       NOT NULL COMMENT '1国家 2省州 3城市 4区县 5街道镇',
  region_type   VARCHAR(32)   NOT NULL COMMENT 'COUNTRY/PROVINCE/STATE/CITY/DISTRICT/COUNTY/STREET/TOWN',
  path          VARCHAR(256)  NOT NULL COMMENT '物化路径 /id/id/',
  is_leaf       TINYINT       NOT NULL DEFAULT 1 COMMENT '是否末级',
  latitude      DECIMAL(10,7) DEFAULT NULL,
  longitude     DECIMAL(10,7) DEFAULT NULL,
  source        VARCHAR(32)   DEFAULT NULL COMMENT '溯源 CSC/GEONAMES/CN_STATS',
  source_id     VARCHAR(64)   DEFAULT NULL COMMENT '来源原始 id',
  status        TINYINT       NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  sort          INT           NOT NULL DEFAULT 0,
  created_at    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_parent (parent_id, status),
  KEY idx_country_level (country_code, level),
  KEY idx_code (code),
  KEY idx_name (name(64)),
  KEY idx_path (path(64)),
  KEY idx_nearest_lat_lon (latitude, longitude),
  KEY idx_nearest_country_level_lat (country_code, status, level, latitude)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='行政区划树';

-- ----------------------------
-- 接入方 / 长效 Token / 调用统计（2026-07-27）
-- ----------------------------
DROP TABLE IF EXISTS platform_api_access_stat;
DROP TABLE IF EXISTS platform_access_token;
DROP TABLE IF EXISTS platform_access_client;

CREATE TABLE platform_access_client (
  id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  client_code   VARCHAR(64)  NOT NULL COMMENT '接入方编码',
  client_name   VARCHAR(128) NOT NULL COMMENT '展示名',
  status        TINYINT      NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_client_code (client_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='API 接入方';

CREATE TABLE platform_access_token (
  id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  client_id     BIGINT       NOT NULL COMMENT '接入方 id',
  token_hash    CHAR(64)     NOT NULL COMMENT 'SHA-256(hex)',
  token_prefix  VARCHAR(8)   NOT NULL COMMENT '明文前缀（排障）',
  status        TINYINT      NOT NULL DEFAULT 1 COMMENT '1有效 0吊销',
  created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_token_hash (token_hash),
  KEY idx_client_status (client_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='API 访问令牌（长效，再签发即吊销旧值）';

CREATE TABLE platform_api_access_stat (
  id              BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
  client_code     VARCHAR(64)   NOT NULL COMMENT '调用来源',
  called_at       DATETIME(3)   NOT NULL COMMENT '调用时间',
  api_key         VARCHAR(128)  NOT NULL COMMENT 'METHOD + 规范化路径',
  request_params  VARCHAR(2048) DEFAULT NULL COMMENT '入参快照（截断）',
  success         TINYINT       NOT NULL COMMENT '1成功 0失败（含 BizException）',
  error_type      VARCHAR(128)  DEFAULT NULL COMMENT '失败异常简名',
  cost_ms         INT           DEFAULT NULL COMMENT '耗时毫秒',
  created_at      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_called_client_api (called_at, client_code, api_key),
  KEY idx_client_day (client_code, called_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='API 调用记录（支撑日聚合统计）';

-- ----------------------------
-- 邮政编码库（GEO-003；增量脚本见 sql/geo_postal_code_007.sql）
-- 数据由 scripts/geo/30_import_postal_codes.py 离线导入
-- ----------------------------
DROP TABLE IF EXISTS geo_postal_code;
CREATE TABLE geo_postal_code (
  id                 BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
  country_code       CHAR(2)       NOT NULL COMMENT '国家 ISO2',
  postal_code        VARCHAR(16)   NOT NULL COMMENT '邮政编码',
  city_name          VARCHAR(128)  NOT NULL COMMENT '城市/坊社/地名（本地名）',
  city_name_norm     VARCHAR(128)  NOT NULL COMMENT '城市名归一化检索键（小写、去音调、去空格、去行政前缀）',
  province_name      VARCHAR(128)  DEFAULT NULL COMMENT '省/州/直辖市名（本地名）',
  province_name_norm VARCHAR(128)  NOT NULL DEFAULT '' COMMENT '省名归一化检索键（无省名时为空串）',
  admin2_name        VARCHAR(255)  DEFAULT NULL COMMENT '二级行政区名（GeoNames admin2；IN 县/ID 市/县）',
  admin2_norm        VARCHAR(255)  DEFAULT NULL COMMENT '二级行政区归一化检索键（去 Kota/Kabupaten/Provinsi 等行政前缀）',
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
  KEY idx_country_admin2 (country_code, admin2_norm),
  KEY idx_country_postal (country_code, postal_code),
  KEY idx_region (region_id),
  KEY idx_province_region (province_region_id),
  KEY idx_source (source)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='邮政编码库（国家+城市/区划 → 邮编）';
