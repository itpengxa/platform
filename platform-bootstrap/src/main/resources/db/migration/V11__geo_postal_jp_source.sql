-- =============================================================================
-- V11（GEO-004 高保/补全）：登记日本郵便官方邮编数据源（JP_JAPANPOST_2026）
-- 数据由 scripts/geo/39_import_jp_official_postal.py 导入并直绑 JP L2/L3/L4；
-- 与 GeoNames（社区源）并存，查询结果按 source 区分，不删除既有 GEONAMES 行。
-- =============================================================================

INSERT INTO geo_postal_source
  (code, country_code, name, source_type, official, license, homepage, priority, enabled, notes)
VALUES
  ('JP_JAPANPOST_2026', 'JP', '日本郵便 郵便番号データ（公式 KEN_ALL）', 'OFFICIAL', 1,
   '日本郵便 郵便番号データ利用規約',
   'https://www.post.japanpost.jp/zipcode/download.html', 110, 1,
   '公式 KEN_ALL（2026-11-25 更新）; 47 都道府県; 市区町村/町域汉字直绑 L3/L4; 与 GeoNames 并存')
ON DUPLICATE KEY UPDATE
  name = VALUES(name), source_type = VALUES(source_type), official = VALUES(official),
  license = VALUES(license), homepage = VALUES(homepage), priority = VALUES(priority),
  enabled = VALUES(enabled), notes = VALUES(notes);
