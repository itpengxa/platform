-- GEO-004 中国大陆 L1-L5：启用 CN（status=1, max_level=5），与 Flyway V12__geo_cn_enable.sql 等价
-- 区划数据由 scripts/geo/42_import_cn_admin.py 导入
USE platform;
UPDATE geo_country SET status = 1, max_level = 5 WHERE iso2 = 'CN';
