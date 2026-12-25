-- GEO-004 高保：邮编二级行政区（GeoNames admin2，IN/ID 城市/县匹配；2026-12-25）
-- IN：admin2=district（Mumbai/New Delhi/Bengaluru 等）；ID：admin2=Kota/Kabupaten（Kota Bandung/Kota Denpasar 等）。
-- 列可空；非 IN/ID 行由后续导入脚本按需写入；检索排序仅在 IN/ID 启用 admin2（见 GeoPostalCodeMapper.xml）。
ALTER TABLE geo_postal_code
  ADD COLUMN admin2_name VARCHAR(255) DEFAULT NULL COMMENT '二级行政区名（GeoNames admin2；IN 县/ID 市/县）',
  ADD COLUMN admin2_norm VARCHAR(255) DEFAULT NULL COMMENT '二级行政区归一化检索键（去 Kota/Kabupaten/Provinsi 等行政前缀）',
  ADD INDEX idx_country_admin2 (country_code, admin2_norm);
