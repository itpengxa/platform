# GEO 文档（与代码对照）

本目录为代码仓内同步副本（GEO-001/002 权威原文在工作空间；GEO-003 评审与邮编文档以本目录为准）：

- 需求：`/Users/a0000/Documents/AICoding/GEO-001/需求分析/全球行政区划基础服务_需求分析.md`（§十二 GEO-002）
- 概要设计：`/Users/a0000/Documents/AICoding/GEO-001/设计/GEO-002-第二期统一概要设计.md`
- 架构分析（类/API/表一一映射）：`/Users/a0000/Documents/AICoding/GEO-001/设计/GEO-002-架构分析-代码对照.md`

代码根：`/Users/a0000/IdeaProjects/platform`

修订日期：2026-08-03（验收逻辑后回写，要求文档与实现一一对应）

## 本目录文档

| 文档 | 说明 |
|------|------|
| [`项目结构评审与改进建议.md`](项目结构评审与改进建议.md) | 结构梳理、数据质量核查（VN 父级错挂、存储冗余、ID 号段冲突等）与分级改进建议；含 2026-12-25 实施结果、备份/回滚 |
| [`邮政编号接口与数据覆盖.md`](邮政编号接口与数据覆盖.md) | GEO-003 接口说明、数据来源/许可、VN/全球覆盖与缺失口径、运维命令 |
| [`legacy_snapshots_manifest_20261225.csv`](legacy_snapshots_manifest_20261225.csv) | 已归档的 200 张历史 `geo_region_<cc>` 快照清单（行数 / 原 CHECKSUM / 文件名 / sha256） |
| [`legacy_snapshots_VERIFY_20261225.txt`](legacy_snapshots_VERIFY_20261225.txt) | 200 张快照回放校验通过凭据（`VERIFY_OK`）；归档文件本体在 `~/Downloads/GEO-001/归档备份/20261225/snapshots/` |
| [`data_audit_20261225.txt`](data_audit_20261225.txt) | 第二轮后（高保/城市补全前）`31_geo_data_audit.py` 巡检输出（PASS，15 项 / 0 FAIL / 1 WARN） |
| [`data_audit_20261225_after_fill.txt`](data_audit_20261225_after_fill.txt) | 第三轮（JP 官方源 + 城市级补全后）巡检输出（PASS，17 项 / 0 FAIL / 1 WARN；邮编 1,839,696 行、来源 3 个） |
| [`data_audit_20261225_cn.txt`](data_audit_20261225_cn.txt) | **第四轮（中国大陆 L1–L5 + GeoNames CN 邮编）**巡检输出（**PASS，19 项 / 0 FAIL / 1 WARN**；含 `cn.admin`/`postal.cn`；邮编 1,842,048 行/112 国） |
| [`backup_sha256_20261225.txt`](backup_sha256_20261225.txt) | 层级修复前备份、ID 序列迁移前备份、快照 manifest/VERIFY 的 sha256 清单 |
| [`街道拆表迁移方案.md`](街道拆表迁移方案.md) | P0-3 行政区划/街道拆表评估、目标模型、迁移窗口步骤、校验与回滚（**未执行**） |
| [`street_split_assessment_20261225.txt`](street_split_assessment_20261225.txt) | `35_plan_street_split.py` 只读评估输出（10,110,296 行 / 街道 9,402,052 / 行政 708,244） |
| [`openapi.json`](openapi.json) / [`openapi.yaml`](openapi.yaml) | OpenAPI 3.0.1 契约快照（**51 paths / 55 操作**：含 `/api/geo/v1/geocode/ip`；IP/reverse 带 `postcode/postcodes`；`PostalCodeVO.admin2Name`；**第 6 轮全量补全接口/参数/请求体/75 Schema/417 字段中文说明+示例、16 中文业务 Tag**；运行期聚合 `/v3/api-docs` + 分组 `/v3/api-docs/api`(10) / `/v3/api-docs/admin`(41)） |
| [`postal_binding_20261225.txt`](postal_binding_20261225.txt) | 非 VN 邮编节点绑定 `34_bind_postal_regions.py --apply` 运行输出与批次统计（第二轮基线） |
| [`城市级邮编覆盖与补全报告.md`](城市级邮编覆盖与补全报告.md) | **第三轮（高保功能）**：IP→经纬度→详细地址+邮编、国家+城市邮编、城市级 L2/L3/L4 缺失核对（156,373→37,662）、JP 官方 KENALL、补全动作/回滚/剩余源缺口（不含 CN；第四轮后见下方报告） |
| [`中国大陆行政区划数据_L1-L5_20261225.md`](中国大陆行政区划数据_L1-L5_20261225.md) | **第四轮（中国大陆）**：官方 DMFW L1–L5（41,909 节点：31/333/2,845/38,699，含和康/和安/两江）、坐标 3,207 点与反查兜底、GeoNames CN 邮编 2,352 行、城市级覆盖 3,062/3,209、全量 670,021→670,022/707,830、备份/回滚/限制 |
| [`多国高保功能测试与修复报告_20261225.md`](多国高保功能测试与修复报告_20261225.md) | **第五/六轮**：Swagger 双分组下拉（API 10 / Admin 41 / 聚合 51）+ 接口/字段说明补全；VN/IN/ID/欧洲多国测试（自测 53 项：50 PASS/0 FAIL/3 INFO）；FR 61 省错挂修复；IN/ID admin2 回填；反查跨阶段/同省/整词；V13/批次 18~23/回滚/限制 |
| [`邮编缺口分析与补全方案_20261225.md`](邮编缺口分析与补全方案_20261225.md) | **第 6 轮（邮编数据）**：启用 228/有数据 112/无数据 116（旧 118 含未启用 SG/PN）；116 国拆 71 有邮编体系（可补）+45 无格式（待核验）；95 国有数据仍缺 16,837 节点（RU 43,538 行未绑定、CA 源仅 1,657 行等）；阶段 A 存量绑定修复 / B GR OSM 试点 / C 稀疏源补全 / D 无体系标注；OSM Overpass 可行性实测 |
| [`postal_gap_analysis_20261225.csv`](postal_gap_analysis_20261225.csv) | 228 国 + 审计国家逐国邮编缺口明细（bucket/格式/行数/绑定数/节点/有效/缺失/覆盖率），由 `scripts/geo/46_postal_gap_analysis.py` 生成 |
| [`Swagger接口文档完善说明_20261225.md`](Swagger接口文档完善说明_20261225.md) | **第六轮（用户反馈）**：缺说明原因、16 中文业务 Tag、55 操作/97 参数/20 请求体/75 Schema/417 字段补全清单与示例、泛型 `Result.data` allOf 兜底、Swagger 使用指引与验证 |
| [`swagger_docs_completeness_20261225.txt`](swagger_docs_completeness_20261225.txt) | 文档完整性运行期实测：聚合/API/Admin 三份文档接口/参数/请求体/字段缺失均为 0，Tag 清单、接口摘要、关键接口与 Schema 字段说明采样 |
| [`multi_country_self_test_20261225.txt`](multi_country_self_test_20261225.txt) / [`swagger_groups_20261225.txt`](swagger_groups_20261225.txt) | 第五/六轮多国高保本地自测（**53 项：50 PASS/0 FAIL/3 INFO**，含 A9 文档完整性）与 Swagger 分组配置/路径清单（API 10 / Admin 41 / 聚合 51） |
| [`eu_hierarchy_and_admin2_repair_20261225.txt`](eu_hierarchy_and_admin2_repair_20261225.txt) | FR 层级修复 + IN/ID admin2 回填 dry-run/回滚/重做/最终校验与批次 18~23 证据 |
| [`data_audit_20261225_multi.txt`](data_audit_20261225_multi.txt) | 第五轮巡检（**21 项 PASS / 0 FAIL / 1 WARN**，带 `--vn-csv`；含 `geo.fr`/`postal.admin2`） |
| [`city_postal_audit_20261225_multi.md`](city_postal_audit_20261225_multi.md) | 第五轮城市级覆盖审计（707,830 / **670,022** / 37,808；FR 修复后 L2 +1；IN/ID 见报告 §3） |
| [`city_postal_audit_20261225_cn.md`](city_postal_audit_20261225_cn.md) | 第四轮城市级覆盖审计（707,830 节点 / 有效 670,021 / 缺 37,809；CN 3,209 / 3,062 / 147）；第五轮最新见 `city_postal_audit_20261225_multi.md`（670,022 / 37,808） |
| [`cn_dmfw_fetch_20261225.txt`](cn_dmfw_fetch_20261225.txt) / [`cn_admin_import_20261225.txt`](cn_admin_import_20261225.txt) / [`cn_postal_import_20261225.txt`](cn_postal_import_20261225.txt) | 中国大陆官方区划抓取/离线重建、区划导入（batch 16，41,909 行 + 3,207 空间点）、CN 邮编导入（batch 17，2,352 行）日志 |
| [`local_self_test_high_trust_20261225.txt`](local_self_test_high_trust_20261225.txt) | **本地部署自测（高保功能）**：`smoke_high_trust_local.py` 对 `http://127.0.0.1:8088`（test profile）实测：部署健康 7 + IP→详细地址+邮编 8 + 国家/城市/区划→邮编 19 + 反查回归 3 = **37 项，36 PASS / 0 FAIL / 1 INFO** |
| [`city_postal_audit_before_20261225.md`](city_postal_audit_before_20261225.md) / [`city_postal_audit_20261225.md`](city_postal_audit_20261225.md) | 城市级邮编覆盖补全前/后审计（`37_audit_city_postal.py`；77.8% → 94.7%，L4 98.2%） |
| [`jp_official_import_20261225.txt`](jp_official_import_20261225.txt) | 日本郵便 KEN_ALL 官方导入（124,842 行，batch 6；`geo_postal_source` JP 官方源登记） |
