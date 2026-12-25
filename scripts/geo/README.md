# 全球行政区划 ETL（scripts/geo）

离线灌库与治理脚本目录。应用运行期**无提供**导入 HTTP 接口；数据变更一律走本目录脚本或交付 DML。

默认库连接：`platform/platform@127.0.0.1/platform`（可用环境变量覆盖，见各脚本 `--help` / 文件头注释）。

---

## 脚本一览

| 脚本 | 作用 |
|------|------|
| `01_download_vn.sh` ~ `08_reshape_vn_hierarchy.py` | 早期越南专用链路（下载/清洗/校验/导入/整形），全球方案已以 10+ 为主 |
| `10_download_world_l123.sh` | 下载 CSC 世界 1~3 级源数据 |
| `11_load_world_l123.py` | 加载 L1~L3 入库（号段编码 + path） |
| `12_download_geonames_l45.sh` | 下载 GeoNames L4/L5（优先 allCountries，失败按国包） |
| `12b_download_l4_by_city.py` | 国包仍缺时：按已有 L3 调 GeoNames API 拉下级（需 `GEONAMES_USER`） |
| `13_import_l4_match_l3.py` | 父名匹配 L3，批量导入 L4 |
| `14_backfill_l3_from_adm2.py` | L3 回填/补齐 |
| `14_reshape_world_hierarchy.py` | 世界层级整形 |
| `15_import_l5_match_l4.py` | 父名匹配 L4，导入 L5 |
| `16_audit_duplicates.py` | 重复数据审计 |
| `17_dedupe_same_parent_name.py` | 同父同名去重（软删） |
| `18_remap_level_ids.py` | 旧号段 → 现行层级号段重映射（含 path/parent 重建） |
| `30_import_postal_codes.py` | 邮编导入（GEO-003）：VN 官方 2025 新邮编对齐 L3 + GeoNames 全球兜底；dry-run/`--apply`，详见脚本头 |
| `31_geo_data_audit.py` | 数据质量巡检（GEO-004，只读）：层级/path、VN 父级与官方 xa.csv、ID 全局序列、邮编覆盖、历史快照残留；FAIL 非 0 退出 |
| `32_repair_geo_hierarchy.py` | 区划层级修复（GEO-004）：VN L3 按 `source_id` 省码回挂 L2 + 全表 path 按层重算；默认 dry-run，`--apply` 前建 bak 表并输出回滚 SQL |
| `33_archive_legacy_snapshots.py` | 历史 `geo_region_<cc>` 快照归档/回放校验/清理（GEO-004）：默认 dry-run；`--apply` 逐表 dump+校验和；`--verify` 恢复临时库比对；通过后 `--drop-originals` |
| `34_bind_postal_regions.py` | 非 VN 邮编节点绑定（P0-3 剩余）：GeoNames 省份/城市名 → `geo_postal_code.province_region_id/region_id`；保守唯一/坐标最近匹配，默认 dry-run，`--apply` 自动备份 + 批次台账 |
| `35_plan_street_split.py` | 行政区划/街道拆表**只读评估**（P0-3 剩余；不迁移）：行数/依赖/体积/风险清单与迁移步骤，详见 `docs/geo/街道拆表迁移方案.md` |
| `36_import_official_postal.py` | 官方邮编 CSV 导入框架（官方化）：须先在 `geo_postal_source` 登记 official=1；默认 dry-run，`--apply` 备份+替换同国同源+批次台账 |
| `37_audit_city_postal.py` | **城市级（L2/L3/L4 非街道）邮编覆盖审计（只读）**：直绑/继承/名称回退/子树聚合/缺失；按层级/国家/类型；`--sources`/`--binding-backup` 可复现补全前基线 |
| `38_fill_city_postal.py` | **城市级缺失邮编补全**（默认 dry-run；`--apply` 备份 `geo_postal_region_bak_<suffix>_fill` + 批次）：同名消歧（L3/L4 同名取 L3）+ 坐标近邻（≤8km，scipy）+ 省级回填；只写 `region_id`/`province_region_id` |
| `39_import_jp_official_postal.py` | **日本郵便官方 KEN_ALL 导入**（`JP_JAPANPOST_2026`，默认 dry-run；`--apply` 备份+直绑 JP L2/L3/L4+批次）；官方 zip 可自动下载或 `--zip` 本地；与 GeoNames 并存 |
| `40_fetch_cn_dmfw.py` | **中国大陆官方区划抓取**：民政部国家地名信息库 `xzqh/getList` → `data/cn_admin/cn_dmfw_20261225.csv`（41,908 行：31 省/333 地/2,845 县/38,699 乡；含和康/和安/两江）；缓存续抓/`--offline`，非写库 |
| `41_extract_cn_coords.py` | 从 xiangyuecn `ok_geo.csv` / `ok_data_level4.csv` 抽取中国大陆 L2–L4 坐标（3,250 行，GCJ-02）与拼音快照；仅保留中心坐标（不含 159MB 边界） |
| `42_import_cn_admin.py` | **中国大陆 L1–L5 导入**（默认 dry-run；`--apply` 备份 3 表+批次+事务；GCJ→WGS 坐标；同步 `geo_region_point` 3,207 点；`--rollback` 已实测；`--sync-points` 可重建 CN 空间点） |
| `43_import_cn_postal.py` | **中国大陆邮编（GeoNames CN，CC BY 4.0 社区源）**：2,352 行按省+4 位地码+拼音匹配官方节点（2,089 行绑定；263 行仅省级）；`--apply` 备份+批次；`--rollback` 已实测 |
| `44_backfill_postal_admin2.py` | **IN/ID 邮编 admin2 回填**（GeoNames allCountries，CC BY 4.0；默认 dry-run；`--apply` 备份 `geo_postal_code_admin2_bak_<suffix>` + 批次；回填 235,017 行 + ID province norm 28,868 行；`--rollback` 已实测） |
| `46_postal_gap_analysis.py` | **邮编缺口分析（只读）**：启用/有数据/无数据国家、71 有邮编体系 vs 45 无格式、95 国节点缺口（源稀疏/未绑定/仅省绑）、输出 CSV；可选读 `37 --json` 与 GeoNames `countryInfo`；不改库 |
| `45_repair_fr_hierarchy.py` | **法国 L3 省→L2 大区 61 处错挂修复 + L4 path 重建**（INSEE 省码→大区码；默认 dry-run；`--apply` 备份 `geo_region_fr_bak_<suffix>` + 批次；`--rollback` 已实测） |
| `data/geonames_countryInfo_20261225.txt` | GeoNames `countryInfo.txt` 快照（CC BY 4.0，32KB）：用于识别各国 Postal Code Format/Regex（区分有邮编体系与无格式）；`46_postal_gap_analysis.py` 默认读取 |
| `data/cn_admin/` | CN 快照与来源：官方 DMFW CSV/manifest、坐标/拼音 CSV/manifest、GeoNames `CN.txt`+readme、`SOURCE.md`（哈希/许可/边界/已知缺口） |
| `geo_batch.py` | 批次台账辅助（`geo_import_batch`）：`30/32/34/36/38/39` 的 `--apply` 自动记录 job/来源/行数/备份引用/耗时；表缺失时降级跳过 |

---

## ID 分配约定（GEO-004 起：全局单序列）

历史数据来自多套号段（20M/30M/40M/500M/600M 且跨层重叠，`geo_region` 内 L2~L5 ID 区间互相覆盖），
**不能再按 ID 推断层级，也不要再按层 MAX(id)+1 兜底**（会撞其它层已占用主键）。

现行规则：

| 项 | 值 |
|----|----|
| 分配真源 | `geo_region_id_seq` 的 `level=0` 行（全局单序列，所有层级共用） |
| 初始/兜底值 | `GREATEST(MAX(geo_region.id), MAX(geo_region_l5.id)) + 1` |
| 取号方式 | `RegionIdAllocator.allocate(level)` 事务内 `UPDATE ... WHERE level=0` 行级锁自增，跨层全局唯一 |
| 历史行 | `level=2~5` 四行保留留档，不再参与分配（值仍为 20,009,724 / 30,211,198 / 41,828,223 / 546,746,687） |
| 迁移 SQL | `sql/geo_region_id_seq_global_008.sql`（幂等；已在本机执行，level=0 = 600,000,701） |
| 校验 | `python3 31_geo_data_audit.py` 检查 `level=0.next_id > 全表最大 ID` |

> 不要再用 `18_remap_level_ids.py` 将新数据重映射到旧号段；新分配 ID 不带层级语义。

---

## 推荐流程（全球 L1~L5）

### 1~3 级（CSC）

```bash
bash 10_download_world_l123.sh
python3 11_load_world_l123.py --apply
```

### 4 级（GeoNames / 回退）

```bash
# 1) 优先 allCountries；失败则按国 XX.zip
bash 12_download_geonames_l45.sh
# 或指定国家：
bash 12_download_geonames_l45.sh TH US JP

# 2) 国包仍缺时：按已有 L3 城市调 GeoNames API（需账号）
export GEONAMES_USER=你的用户名
python3 12b_download_l4_by_city.py --countries TH --limit-cities 5   # 先小范围试
python3 12b_download_l4_by_city.py --countries TH --apply

# 3) 已有国别/全量 txt：父名匹配 L3 批量入库
python3 13_import_l4_match_l3.py --countries TH --apply
```

约定：一般不导入 CN；VN 若已有 4 级可跳过（以脚本内逻辑为准）。

### 5 级

父名匹配已有 **L4**，字段规则与 L4 导入同构：

```bash
python3 15_import_l5_match_l4.py --countries TH --apply   # 参数以脚本为准
```

### 治理

```bash
python3 16_audit_duplicates.py
python3 17_dedupe_same_parent_name.py --apply   # 确认 dry-run 后再 apply
```

---

## 灌库后必做

应用使用三级缓存，灌库或大批量变更后必须清 Redis，否则最长可脏读至 L2 TTL（可达 12~24h）：

```bash
redis-cli --scan --pattern 'platform:geo:*' | xargs redis-cli DEL
# macOS 若无 xargs -r，可改为：
# redis-cli --scan --pattern 'platform:geo:*' | xargs -n 100 redis-cli DEL
```

交付侧现成 DML 也可直接导入（无需跑全套 ETL），见：

`Documents/AICoding/GEO-001/交付/配置/README.md`

---

## 库账号与环境变量

| 项 | 默认 |
|----|------|
| Host | `127.0.0.1` |
| Database / User / Password | `platform` / `platform` / `platform` |

具体覆盖方式见各 Python 脚本（常见为 `MYSQL_*` 或命令行参数）。GeoNames API 需 `GEONAMES_USER`。

---

## 邮政编码导入（GEO-003）

```bash
# dry-run（校验对齐率/覆盖率，不写库）
python3 30_import_postal_codes.py
# 全量导入（会 TRUNCATE 邮编表后重建 VN + GeoNames；约 9 分钟）
python3 30_import_postal_codes.py --apply
# 离线文件 / 只导 VN / 只导 GeoNames
python3 30_import_postal_codes.py --apply --vn-csv xa.csv --vn-tinh-csv tinh.csv --geonames-zip allCountries.zip
python3 30_import_postal_codes.py --apply --only-vn
python3 30_import_postal_codes.py --apply --only-geonames
```

- 表 DDL：`sql/geo_postal_code_007.sql`；导入后务必清缓存 `redis-cli --scan --pattern 'platform:geo:postal:*' | xargs -r redis-cli DEL`。
- 数据源：Địa Chỉ Việt（CC BY 4.0，VN，依据 QĐ 2334/QĐ-BKHCN 2025）与 GeoNames postal codes（CC BY 4.0，其他启用国家）；VN 不导 GeoNames。
- 覆盖/缺失口径见 `docs/geo/邮政编号接口与数据覆盖.md`。

## 数据质量巡检 / 层级修复 / 历史快照归档（GEO-004）

```bash
# 只读巡检（推荐导入/修复后 + 定期任务；可选 --vn-csv 交叉核对官方数据）
python3 31_geo_data_audit.py --vn-csv /tmp/postal/xa.csv

# 区划层级修复：默认 dry-run；--apply 自动建 bak 表、事务更新并校验
python3 32_repair_geo_hierarchy.py --vn-csv /tmp/postal/xa.csv --vn-tinh-csv /tmp/postal/tinh.csv
python3 32_repair_geo_hierarchy.py --apply --vn-csv /tmp/postal/xa.csv --vn-tinh-csv /tmp/postal/tinh.csv

# 历史 geo_region_<cc> 快照表（200 张 / 46,876,391 行 / ~31.8 GB）归档 → 回放校验 → 清理
python3 33_archive_legacy_snapshots.py                       # dry-run
python3 33_archive_legacy_snapshots.py --apply --out-dir <归档目录>
python3 33_archive_legacy_snapshots.py --verify --out-dir <归档目录>          # 默认加速回放（去非唯一二级索引，保留 PK/UNIQUE；并发 3）
python3 33_archive_legacy_snapshots.py --verify --full-schema --out-dir <归档目录>   # 按原始 DDL 完整回放（慢）
python3 33_archive_legacy_snapshots.py --drop-originals --out-dir <归档目录>   # 仅 VERIFY_OK 且 manifest 一致才允许
```

- **2026-12-25 已执行结果**：VN L3 回挂 1,617 行 + path 重算（L3 3 / L4 224,461 / L5 77,999），VN 官方核对 3,321/3,321；全库 path 不一致 199,187 → 0；快照 200 张已归档并逐表回放校验通过后 DROP。
- 归档目录（本机，外部备份）：`/Users/a0000/Downloads/GEO-001/归档备份/20261225/`
  - `geo_region_hierarchy_backup_20261225.sql.gz`（层级修复前 VN 全量 + path 异常行）
  - `snapshots/*.sql.gz` + `snapshots/manifest.csv`（200 张快照、行数、CHECKSUM、sha256）+ `snapshots/VERIFY_OK`
  - `geo_region_id_seq_before_global_20261225.sql.gz`（ID 序列迁移前备份）
- 修复用 bak 表保留在库内便于立即回滚：`geo_region_vn_bak_20261225`（198,491 行）、`geo_region_path_bak_20261225`（199,187 行）；确认稳定后可另行清理。
- 归档的 200 张快照是**修复前**的历史副本（如 `geo_region_vn` 仍带旧错挂），仅作留档，勿直接回灌生产。

## 非 VN 邮编节点绑定 / 官方化 / 拆表评估（GEO-004 第二轮）

```bash
# 非 VN 邮编 → 区划节点绑定（dry-run 约 7 分钟；--apply 备份+更新约 11 分钟）
python3 34_bind_postal_regions.py                     # dry-run 统计覆盖率
python3 34_bind_postal_regions.py --apply --backup-suffix 20261225
# 结果（2026-12-25，批次 id=4）：GeoNames 1,711,533 行；
#   已绑定节点 1,006,536（58.8%）= province 888,910（51.9%）+ region 418,571（24.5%）；
#   其中 region-only 117,626（城市匹配但无 L2 祖先，如 PT 大陆 L3 直挂 L1，province 保持 NULL）、province-only 587,965；
#   悬空引用 0；备份表 geo_postal_region_bak_20261225（1,711,533 行，原绑定列）；批次台账 geo_import_batch。
# 局限：GeoNames 省/市为拉丁转写，RU/SI/TH/JP 等本地文字国家命中低；未命中保持 null，不猜测、不改原文。

# 官方化：先登记官方源（geo_postal_source，Flyway V10），再导入标准化官方 CSV
# 表头：postal_code,city_name,province_name[,latitude,longitude,source_id]
python3 36_import_official_postal.py --country XX --source-code XX_OFFICIAL_YYYY --csv official.csv   # dry-run
python3 36_import_official_postal.py --country XX --source-code XX_OFFICIAL_YYYY --csv official.csv --apply
# 当前仅 VN_DIACHI_2026 为官方源（由 30 导入）；其它国家待取得官方数据与许可后登记接入（仓库不内置未核实数据）

# 行政区划/街道拆表：只读评估 + 方案（未执行迁移，需窗口 + 应用切读）
python3 35_plan_street_split.py
```

- 批次台账：`geo_import_batch`（Flyway V9 / `sql/geo_import_batch_009.sql`）；`30/32/34/36 --apply` 自动写 RUNNING→SUCCESS/FAILED；失败行保留追溯。
- 数据源注册表：`geo_postal_source`（Flyway V10 / `sql/geo_postal_source_010.sql`）；`official=1` 表示官方权威源，同国多源按 `priority` 评估权威优先级。
- 拆表评估结论（2026-12-25）：`geo_region` 10,110,296 = 街道 9,402,052 + 行政/居民点 708,244；非街道节点挂街道父级 = 0；`geo_region_l5` 35,936,244 全为 STREET；拆表需应用切读，**本次未执行**，详见方案文档。
- 城市级补全（第三轮，2026-12-25，详见 `docs/geo/城市级邮编覆盖与补全报告.md`）：
  - 日本官方 KEN_ALL：`39_import_jp_official_postal.py --apply` → 124,842 行，直绑 L3 1,719 / L4 108,895；JP 缺失 103,625 → 12（L4 全继承覆盖）；
  - `38_fill_city_postal.py --apply` → 350,231 行更新（同名消歧 5,703 + 坐标近邻 344,528 行/28,669 新节点）；GEONAMES region 418,571→768,802、province 888,910→1,051,672；备份 `geo_postal_region_bak_20261225_fill`；
  - 审计：L2/L3/L4 有效覆盖 **548,248→666,959（77.8%→94.7%）**；缺 37,662（无源国家 20,971 + 源覆盖/文字/坐标缺口 16,691，主要 CA/RU/PR/ES/TH/CY/MA/FR）；未用省级/任意邮编硬凑；
  - 回滚：`UPDATE geo_postal_code p JOIN geo_postal_region_bak_20261225_fill b ON b.id=p.id SET p.region_id=b.region_id,p.province_region_id=b.province_region_id WHERE p.source='GEONAMES'`；JP 官方 `DELETE FROM geo_postal_code WHERE source='JP_JAPANPOST_2026'`。
- **中国大陆 L1–L5（第四轮，2026-12-25，详见 `docs/geo/中国大陆行政区划数据_L1-L5_20261225.md`）**：
  - 官方来源：民政部国家地名信息库（`dmfw.mca.gov.cn` `xzqh/getList`，459 响应缓存，2026-12-25 抓取）；**41,909 行**（CN + 31 省/333 地级/2,845 县级/38,699 乡级）；含和康县/和安县/两江新区；官方层级跨级保留（直辖市/省直辖县/直筒子市），**不造合成节点**；
  - 坐标：xiangyuecn `ok_geo` 2025（MIT，GCJ-02→WGS84）；L2 31/31、L3 333/333、L4 2,843/2,845（和康/和安缺）；L5 无；`geo_region_point` 同步 CN 3,207 点；反查 `countryCode=CN` 增 L4 区县 15km 兜底；
  - 邮编：GeoNames CN（CC BY 4.0）2,352 行 → 2,089 行匹配（L4 1,829 / L3 260），263 行仅省级；CN L2–L4 城市级有效覆盖 3,062/3,209（95.4%）；`GeoServiceImpl` 增 L5 继承父 L4；
  - 回滚：`43 --rollback` → `42 --rollback`（删 CN 空间点/区划、恢复 country/seq）；备份 `geo_country_cn_bak_*`/`geo_region_cn_bak_*`/`geo_region_id_seq_cn_bak_*`/`geo_postal_code_cn_bak_*`；批次 8~17（测试/回滚/最终 16、17）；
  - 门禁：`31` 增 `cn.admin`（FAIL）与 `postal.cn`（INFO）→ 第四轮带 `--vn-csv` 19 项（gate 默认 18 项）；第五轮再增 `geo.fr`（FAIL）/`postal.admin2`（INFO）→ **21 项（gate 默认 20 项）**；`--all` 通过。
- **多国重点与欧洲修复（第五轮，2026-12-25，详见 `docs/geo/多国高保功能测试与修复报告_20261225.md`）**：
  - Swagger：`OpenApiConfig` 分组 `api`（10 paths）/`admin`（41 paths），Swagger UI 顶部下拉；聚合 `/v3/api-docs` 51 paths 保留；
  - 反查：跨阶段择优（L4 城市/公社）、原始 state 同省/州优先、整词兜底 `searchLoose`（Kota/Kabupaten/Provinsi）、距离/层级 tie-break；巴黎/里昂/马赛/柏林/马德里/伦敦/Beauvais/Jakarta/Denpasar/Surabaya 全部修正；公共区域搜索前缀无结果回退整词；DE L2 省名包含兜底（`Berlin`→`Land Berlin`）；
  - 数据：`44` IN/ID admin2 回填（IN 155,528 / ID 79,489；V13 列+索引；IN/ID 城市/县查询按 admin2 优先）；`45` FR 层级修复（61 省 + 19,970 L4 path；Paris `/75/20006348/30165578/`）；备份/回滚/重做批次 18~23；
  - 测试：单测 **169（33 类）**；多国自测 **53 项（50 PASS / 0 FAIL / 3 INFO）**；`31` **21 项 PASS/1 WARN**；`37` 707,830 / 670,022（94.7%）/ 37,808；Flyway **V13**；库 **36 表 / 22.52 GiB**。
- **Swagger 接口/字段说明补全（第六轮反馈，2026-12-25，详见 `docs/geo/Swagger接口文档完善说明_20261225.md`）**：16 个中文业务 Tag、55/55 接口摘要+说明、97 参数、20 请求体、75 Schema/417 字段说明与示例；泛型 `ResultXxx.data` 用 `allOf+description` 兜底；`OpenApiDocumentationTest` + selftest A9 防回归；快照/证据已更新。
- CI 数据门禁：`scripts/ci/geo_data_gate.sh --offline`（离线）/ `--live`（跑 31）/ `--city`（跑 37）/ `--all`；工作流见 `.github/workflows/`。

## 注意

- 生产数据变更先 **dry-run**，再 `--apply`；重要操作前备份表（如 `18_remap` 可能生成 bak 表）。
- 去重为软删（`status`），以脚本实现为准。
- 源数据许可：CSC 等为 ODbL；GeoNames 遵循其服务条款与配额。
- 修复/归档脚本默认走本机 root socket（`MYSQL_ARCHIVE_USER=root`），仅用于治理；业务读写仍用 `platform` 账号。
