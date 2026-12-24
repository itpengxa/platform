# 中国大陆行政区划与邮编数据快照（L1–L5，2026-12-25）

本目录为 `scripts/geo/40~43` 的可复现输入快照；**只包含中国大陆（31 个省级单位）**，
香港/澳门/台湾由既有独立国家条目承载，不在此快照内。

## 1. 官方行政区划（L2 省 → L5 乡级）

| 项 | 值 |
|----|----|
| 来源 | 民政部 **国家地名信息库**（https://dmfw.mca.gov.cn/ ，页面 `search.html` 的区划树） |
| 接口 | `GET https://dmfw.mca.gov.cn/xzqh/getList`（`?code=<12位区划码>`；公开页面同款接口，无需登录） |
| 抓取时间 | 2026-12-25 06:38–06:40（CST）；459 个响应缓存于 `/tmp/cn_admin/dmfw_raw`（未入库仓，可重抓） |
| 抓取脚本 | `scripts/geo/40_fetch_cn_dmfw.py`（支持缓存续抓/`--offline` 重建） |
| 快照文件 | `cn_dmfw_20261225.csv`（UTF-8 BOM；`code,name,level,type,parent_code`） |
| 行数 | **41,908**：省 31 / 地级 333 / 县级 2,845 / 乡级 38,699 |
| SHA-256 | `053debfdcf6e33f87913cd7a1ed87a98ad3abe1f191bcfc31fbcc0e6456fb986` |
| 清单 | `cn_dmfw_20261225.manifest.json`（含各类型计数、预期新单元、8 个无乡级县级节点） |

官方层级与类型（实测）：
- L1 省 31：省 22、自治区 5、直辖市 4；
- L2 地级 333：地级市 293、自治州 30、地区 7、盟 3；
- L3 县级 2,845：县 1,301、市辖区 976、县级市 397、自治县 117、旗 49、自治旗 3、林区 1、特区 1；
- L4 乡级 38,699：镇 21,536、街道 9,144、乡 6,908、民族乡 955、苏木 153、区公所 2、民族苏木 1。

**最新区划核对（官方当前值，非 2023 NBS 旧数据）**：
- 含新疆和田新设 **和康县**（653228；昆岭镇、吉良镇）、**和安县**（653229；红柳镇、甜水海镇）；
- 含重庆 **两江新区**（500157；2026 撤销江北区/渝北区设立，官方 25 个区 + 两江新区共 26 个市辖区 + 12 县）；
- 含三沙 **西沙区 / 南沙区**（460302/460303）；
- 不含台湾/香港/澳门（另由 HK/MO/TW 国家条目承载；金门县作为泉州市县级节点保留官方列示，但无乡级）。

**已知官方边界**：8 个县级节点在官方库中无乡级子节点（`l3_without_township`）：
三亚市 4 区（海棠/吉阳/天涯/崖州）、三沙市 2 区（西沙/南沙）、温州龙港市、泉州金门县。
保留为 L4 叶子（`is_leaf=1`），不编造乡级。

## 2. 坐标与拼音（L2–L4）

| 项 | 值 |
|----|----|
| 来源 | `xiangyuecn/AreaCity-JsSpider-StatsGov` Release **2025.251231.260403**（2026-04-03） |
| 文件 | `ok_geo.csv`（159MB，坐标边界；sha256 `ac2641b1cb137d099779f49b21b965919591af9d82a29a911f6270530fef8ed7`）；`ok_data_level4.csv`（sha256 `2bdaeef67fd6e4ade5aa8fba6b5fd2e72f140bb5691da7c42b67d32fe35e1001`） |
| 许可 | 仓库 MIT；`ok_geo` 坐标为高德 **GCJ-02**；数据由 国家地名信息库 2025-12-31 + 腾讯地图 2025-11-19 + 高德区划合并，使用请同时遵守上游条款（见仓库 README） |
| 抽取 | `41_extract_cn_coords.py`（只取中国大陆 deep 0/1/2，去边界仅留中心坐标；不取乡级） |
| 坐标快照 | `cn_coords_2025.csv`：**3,250** 行（31 + 370 + 2,849；compact id + GCJ lon/lat）；sha256 `6db037ca47e62ff60b6d9983e54bdec795f137621cc4b2e0d9cc930deafa3f41` |
| 拼音快照 | `cn_pinyin_2025.csv`：3,250 行（L2–L4 拼音，邮编匹配辅助）；`cn_pinyin_2025.manifest.json` |
| 转换 | `42_import_cn_admin.py` 导入时按官方 12 位码匹配（省前 2 / 地前 4 / 县前 6），GCJ-02 → WGS-84 迭代反算（roundtrip < 1e-7°） |
| 覆盖 | L2 31/31、L3 333/333、L4 **2,843/2,845**（仅新设和康县/和安县缺坐标，置 NULL）；**L5 无坐标**（官方/免费源未提供） |

>`geo_region_point` 同步 CN 有坐标节点 3,207 个（派生空间索引；`42 --sync-points` 可重建/同步）。
> 反查：`countryCode=CN` 时新增 L4 区县 15km 兜底（`ReverseGeocodeService.CN_DISTRICT_STAGE`），
> 解决直辖市/省直辖县无 L3 的问题；IP 定位传入供应商国家码，故中国 IP 可命中区县级。

## 3. 中国大陆邮编（社区兜底源，非官方）

| 项 | 值 |
|----|----|
| 来源 | **GeoNames** `CN.zip`（`https://download.geonames.org/export/zip/CN.zip`，dump 日期 2026-12-24） |
| 许可 | **CC BY 4.0**（GeoNames readme；见 `geonames_cn_postal/readme.txt`） |
| 文件 | `geonames_cn_postal/CN.txt`：**2,352** 行，2,349 个 6 位邮编；sha256 `b5bd0ed5f23dca23431e33f1450c04cd308e2a74116f40e23cc7f89265eaac0f`；`readme.txt` 一并保留 |
| 导入 | `43_import_cn_postal.py`（按省 + GeoNames admin2 4 位码 + 拼音匹配官方节点；`city_name/province_name` 使用官方中文名，`city_name_norm` 与 Java 归一化一致） |
| 匹配结果 | **2,089/2,352（88.8%）** 绑定到官方节点：L4 区县 1,829 行 / 1,801 节点（63.3%）；L3 地市 260 行 / 251 节点（75.4%）；其余 263 行仅绑定省级（保留英文地名，不猜测） |
| 说明 | 非官方逐点邮编；县级行坐标常为地级驻地近似；北京东城/西城/朝阳/海淀/丰台/石景山、上海黄浦等区在 GeoNames CN 中无记录（见审计缺失）；官方中国邮政无公开批量下载源，未引入未授权抓取数据 |

## 4. 复现 / 校验

```bash
# 1) 官方区划快照（联网；已有缓存则复用）
/usr/bin/python3 scripts/geo/40_fetch_cn_dmfw.py --raw-dir /tmp/cn_admin/dmfw_raw
# 2) 坐标/拼音抽取（需 ok_geo.csv / ok_data_level4.csv，下载见仓库 release）
/usr/bin/python3 scripts/geo/41_extract_cn_coords.py --geo /tmp/cn_admin/xy/geo/ok_geo.csv \
  --level4 /tmp/cn_admin/xy/out/ok_data_level4.csv
# 3) 导入（默认 dry-run；--apply 建备份+批次；--rollback 回滚）
/usr/bin/python3 scripts/geo/42_import_cn_admin.py --apply --backup-suffix 20261225
/usr/bin/python3 scripts/geo/43_import_cn_postal.py --apply --backup-suffix 20261225
# 4) 审计
/usr/bin/python3 scripts/geo/31_geo_data_audit.py --vn-csv /tmp/postal/xa.csv
/usr/bin/python3 scripts/geo/37_audit_city_postal.py
```

回滚见 `docs/geo/中国大陆行政区划数据_L1-L5_20261225.md` §6；批次台账在 `geo_import_batch`（CN 相关 8~17，最终成功批次 16/17）。
