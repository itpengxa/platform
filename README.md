# platform（底座）

模块化单体 **基础能力服务**：**全球行政区划查询（GEO-001）**、**缺省上报/后台管理/经纬度反查（GEO-002）**、**邮政编码查询（GEO-003）**。

业务方通过 HTTP 调用。GEO 调试页与嵌入选择器由 **platform-bootstrap** 静态资源提供（见下文「页面入口」）；`platform-web-ui` 仅为 Maven 占位模块。

| 项 | 说明 |
|----|------|
| 需求 | GEO-001 全球行政区划基础服务；GEO-002 二期；GEO-003 邮编查询 |
| 运行时 | **JDK 21** + Spring Boot **3.3** + Virtual Threads |
| 契约兼容 | `platform-api` / `platform-geo-client` 可按 **JDK 8** 编译接入 |
| 默认端口 | **8088** |
| 数据规模 | 约 250 国家 + 主表 1,015 万行（含中国大陆 **41,909** 行 L1–L5）+ L5 拆表 3,594 万行 + 邮编 **184.2 万条**（VN 官方 3,321 + JP 官方 124,842 + GeoNames 1,713,885=原 1,711,533 + 中国大陆 2,352）；第五轮后 **36 表 / 22.52 GiB**（含 FR 层级/admin2 两备份表；详见 `docs/geo/`） |
| 前端 / 文档 / 迁移 | `frontend/`（Vite，picker v1.1.7 收敛）→ 构建到 `platform-bootstrap/static`；OpenAPI **51 paths** + Swagger 双分组下拉（API 10 / Admin 41）+ **55 操作/417 字段中文说明与示例**；Flyway 基线 8（V9~V13）；IP 定位 + 经纬度反查均返回邮编；**中国大陆 L1–L5 官方数据 + 社区邮编**；越南/印度/印尼/欧洲多国重点测试与修复 |

详细文档见本仓 `docs/geo/`（结构评审、邮编接口与覆盖）及 `~/Documents/AICoding/GEO-001/`。

---

## 1. 能力一览

- 国家列表（关键词 / ISO2；列表默认**不含**大字段 `iconBase64`）
- 父子级联下钻（`children`）
- 子树查询（`tree`，国家级 depth 封顶可配，行数硬限制可配；`LIMIT maxRows+1` 探测截断，恰好 maxRows 行合法放行）
- 祖先链回显（`path`）
- 关键词前缀搜索（**强制国家维度**，禁止 `%`/`_`；2 分钟短缓存 + 写操作按国清理）
- 邮政编码查询：`国家 + 城市名` 或 `国家 + 区划节点` → 邮编列表（VN 官方 2025 新邮编 3,321 坊/社 100% 对齐；JP 官方 KEN_ALL 124,842 行；**中国大陆 GeoNames 社区源 2,352 行** + 官方区划 41,909 节点；其他 110 国 GeoNames 兜底；L2/L3/L4 城市级有效覆盖 94.7%，中国大陆 95.4%；L5 继承父 L4 邮编）
- **中国大陆 L1–L5**：`CN` 已启用（`max_level=5`）：31 省 / 333 地级 / 2,845 县级 / 38,699 乡级（官方国家地名信息库快照，含和康县/和安县/两江新区）；L2–L4 坐标 3,207 点，`geo_region_point` 空间同步；`countryCode=CN` 反查支持 L4 区县 15km 兜底（直辖市/省直辖县）
- **Swagger 分组下拉 + 接口/字段说明（第五/六轮）**：`/swagger-ui.html` 顶部 `Select a definition` 切换 **API 接口（`/v3/api-docs/api`，10 paths：`/api/geo/**` + Token 签发）** 与 **Admin 管理接口（`/v3/api-docs/admin`，41 paths）**；聚合 `/v3/api-docs` 保留 51 paths 兼容；`online` 由 `PLATFORM_OPENAPI_ENABLED` 控制。**第 6 轮补全全部文档说明**：16 个中文业务 Tag、55/55 接口摘要+详细说明、97/97 参数说明、20/20 请求体说明、75/75 Schema 类说明、417/417 字段说明与示例（含含 admin2、检索/匹配/错误码/数据来源等实际语义）；泛型 `Result.data` 用 `allOf+description` 兜底；详见 [`docs/geo/Swagger接口文档完善说明_20261225.md`](docs/geo/Swagger接口文档完善说明_20261225.md)
- **多国高保（第五/六轮）**：越南/印度/印尼/欧洲重点国家反查、城市/区划邮编、多国 IP→详细地址+邮编；IN/ID 邮编按 GeoNames **admin2** 城市/县优先（`Kota Bandung/Kota Denpasar/Mumbai/New Delhi`；V13）；FR 61 个省错挂修复（Paris 归 Île-de-France）；反查跨阶段/同省上下文/整词兜底；多国自测 **53 项（50 PASS / 0 FAIL / 3 INFO）**（含 Swagger 文档完整性校验）
- **高保功能**：`GET /api/geo/v1/geocode/ip` IP→经纬度→详细地址（必带邮编，`address.postcode` + `postalCode/postcodes`）；`/geocode/reverse` 同步返回邮编；`/geocode/ip` 支持主/备 IP 源自动回退（ip-api/ipinfo）
- 多语言展示名：`lang=local|en|zh`（缓存 Key 不含 lang，Service 层计算 `displayName`）
- 三级缓存：Caffeine → Redis → DB（singleflight + TTL 抖动 + 负缓存）
- IP 限流 + DB Token 鉴权（yml 独立开关；online 强制开鉴权）；管理端 online 启动门禁（弱默认密码/密钥 fail-fast）
- 经纬度反查（本库坐标近邻优先 + Nominatim 兜底）、缺省上报、数据看板、运行时配置、缓存运维与操作审计
- 数据治理：层级修复（VN L3 父级/path、**FR 省→大区 61 处错挂** `45`）、数据质量巡检、历史快照归档校验（`scripts/geo/31~33`）；非 VN 邮编节点绑定、官方源注册/导入框架、街道拆表只读评估（`34~36`）；JP 官方 KENALL 导入 + 城市级缺失补全 + L2/L3/L4 覆盖审计（`37~39`）；**中国大陆官方 L1–L5 区划 + 坐标 + 社区邮编（`40~43`）**；**IN/ID admin2 回填（`44`）与 FR 层级修复（`45`）**
- 数据可复现与可观测：Flyway（V9~V13）+ `geo_import_batch` 批次台账（23 批） + `scripts/ci/geo_data_gate.sh`；Actuator/Prometheus 指标（API/缓存/限流/反查）；OpenAPI/Swagger（`/v3/api-docs`、`/swagger-ui.html`）
- 前端工程化：独立 `frontend/` Vite 工程（`npm ci && npm run check`），静态产物入库；`/admin/`、`/api/picker`、`/api/validator` URL 保持

---

## 2. 技术栈

| 类别 | 选型 |
|------|------|
| 语言 / 框架 | Java 21、Spring Boot 3.3、Spring Web、Virtual Threads |
| 持久化 | MySQL 8、MyBatis-Plus |
| 缓存 | Caffeine（L1）、Redis（L2） |
| 构建 | Maven 多模块 |
| 测试 | JUnit 5 + **Mockito 5**（`@ExtendWith(MockitoExtension)`） |
| i18n | `MessageSource`（`messages*.properties`） |

---

## 3. 模块说明

```
platform/                          # 父 POM
├── platform-api/                  # 契约：VO + GeoService 接口（JDK 8）
├── platform-common/               # Result / ErrorCode / BizException / LangUtil / i18n
├── platform-geo-service/          # 实现 + Entity + Mapper + 三级缓存（无 Controller）
├── platform-geo-web/              # 用户侧 Controller（区划/邮编/反查/上报）+ TokenIssue
├── platform-geo-admin/            # 管理端 Controller（11 个，按子域拆出）
├── platform-geo-client/           # 可选 HTTP SDK（JDK 8）
├── platform-web-ui/               # Maven 占位（页面在 bootstrap/static）
├── platform-bootstrap/            # 启动入口、Filter、配置、迁移、OpenAPI、执行 JAR
├── frontend/                      # 独立前端工程（Vite；构建输出到 bootstrap/static）
├── sql/                           # schema、增量 SQL 与草稿
└── scripts/geo/                   # 离线 ETL + 数据治理（邮编导入/巡检/修复/归档/绑定/官方源/拆表评估/JP 官方/城市级补全与审计/中国大陆官方区划与邮编）
    └── data/cn_admin/             # 中国大陆数据快照：官方 DMFW 41,908 行 + 坐标/拼音 + GeoNames CN 邮编 + SOURCE.md
scripts/ci/                        # CI 数据门禁脚本；.github/workflows/ 为工作流
```

**依赖方向（单向）：**

```
platform-bootstrap
  └── platform-geo-web
        ├── platform-geo-service
        │     ├── platform-api
        │     └── platform-common → platform-api
        └── platform-common

platform-geo-client → platform-api
```

| Artifact | packaging | 用途 |
|----------|-----------|------|
| `platform-bootstrap` | 可执行 Fat JAR | 独立部署行政区划服务 |
| `platform-geo-service` | jar | 同 JVM 嵌入（不引入 Web） |
| `platform-geo-client` | jar | 其他工程 HTTP 接入 |
| `platform-api` | jar | 契约依赖（VO / 接口类型 / `@GeoApi` / `GeoApiPaths`；JDK 8） |
| `platform-geo-admin` | jar | 管理端 Controller（Web 层按子域拆出；供 bootstrap 装配） |

> 嵌入 `geo-service` 需要 **JDK 21** 运行时；纯 JDK 8 进程请走 **HTTP + geo-client**。

---

## 4. 架构要点

### 4.1 调用链

```
Client → GeoIpRateLimitFilter → GeoAccessAspect(@GeoApi 注解切点: DB Token + 日志/统计/指标) → 用户 Controller
       → Service（GeoServiceImpl / ReverseGeocodeService / GeoReportServiceImpl / GeoPostalCodeCache）
       → GeoDataCache → TieredCache (L1/L2 + Micrometer 指标) → Mapper (L3/DB)

管理端：AdminAuthFilter → platform-geo-admin Controller → Admin Service → 审计/操作日志/缓存清理广播
启动：Flyway（基线 8 → V9/V10）→ 启动门禁（auth/admin）→ Tomcat；/actuator/**、/v3/api-docs、/swagger-ui.html
```

- **限流在鉴权之前**（错误 Token 也会被限流，避免 401 洪水）
- 限流 Filter：`HIGHEST+10`；鉴权在 `@GeoApi` Controller 切面（不再按包名）；鉴权/限流均有 **yml 独立开关**
- 路径常量单一来源：`GeoApiPaths`（Controller 映射 + 限流桶 + 边界判断 `/api/geo/v1abc` 不误匹配）

### 4.2 三级缓存

| 层 | 组件 | 说明 |
|----|------|------|
| L1 | Caffeine | 进程内，约 10min；容量可配 |
| L2 | Redis | TTL 可配 + **jitter** 防雪崩 |
| L3 | MySQL | 回源；per-key **singleflight** 防击穿 |
| 负缓存 | `__NULL__` 哨兵 | miss 短 TTL，防穿透 |
| 搜索短缓存 | `search` TTL 2min | 空结果 30s 负缓存；写操作清 `search:{cc}:*` 并清本地 L1 |
| 指标 | `GeoMetrics` / Micrometer | `geo.cache.requests{layer,result}`、`geo.api.requests/duration`、`geo.rate_limit.requests`、`geo.reverse.requests` |

Key 前缀：`platform:geo:*`（不含 `lang`）；`search` 键 `platform:geo:search:{cc}:{level|'-'}:{limit}:{keyword}`。

### 4.3 数据与 ID 分配（GEO-004 起：全局单序列）

| 层级 | 含义 | 说明 |
|------|------|------|
| L1 | 国家 | `1` ~ `250`（与 country.id 对齐） |
| L2 | 省/州 | 历史数据 ID 混用 20M/30M/40M/500M/600M 多段，**不要按 ID 推断层级** |
| L3 | 城市/坊社 | 以 `level` 字段为准 |
| L4 | 区县/街道 | 允许混合层级（L4 直挂 L2 / L5 直挂 L3），以 `parent_id` 为准 |
| L5 | 街镇/街道 | 主表 + `geo_region_l5` 拆表 |

- **新 ID 分配真源**：`geo_region_id_seq` 的 `level=0` 全局单序列（所有层级共用）；
  `RegionIdAllocator.allocate(level)` 事务内 `UPDATE ... WHERE level=0` 行级锁 `next_id+1`。
  序列行缺失时按 `GREATEST(MAX(geo_region.id), MAX(geo_region_l5.id)) + 1` 灌初值，跨层全局唯一。
- `level=2~5` 旧行保留留档（不再用于分配）；迁移 SQL 见 `sql/geo_region_id_seq_global_008.sql`；勿再跑 `18_remap_level_ids.py` 往旧号段重映射。
- 物化路径 `path` 由父链推导（如 `/1/200000001/300000010/`）；2026-12-25 已全表重算至 0 不一致。
- 详见 `docs/geo/项目结构评审与改进建议.md` P0-5。

### 4.4 表

- `geo_country`：国家元数据（iso2/iso3、名称、电话区号等）
- `geo_region`：行政区划树（level、path、status、多语言名等）
- `geo_region_l5`：L5 街道拆表（3,594 万行；主表 `geo_region` 仍保留 62 万 L5）
- `geo_region_point`：坐标近邻点表（反查用）
- `geo_region_report` / `geo_region_id_seq`：缺省上报、ID 全局序列
- `geo_postal_code`：邮政编码（国家 + 城市/坊社 → 邮编；VN 直连 `region_id`/`province_region_id`，其他按名称检索；来源 `VN_DIACHI_2026` / `GEONAMES`）
- `geo_region_vn_bak_20261225` / `geo_region_path_bak_20261225`：GEO-004 层级修复回滚备份表（确认稳定后可删）

- `geo_import_batch`：数据导入/修复/归档/绑定批次台账（V9；`30/32/34/36 --apply` 自动记录，保留 FAILED 以便追溯）
- `geo_postal_source`：邮编数据源注册表（V10；`VN_DIACHI_2026` 官方 priority 100、`GEONAMES` 社区 priority 10）
- `geo_postal_region_bak_20261225`：非 VN 绑定前原始绑定列备份（1,711,533 行，可回滚）
- `flyway_schema_history`：Flyway 历史（baseline 8 / V9 / V10）

> 2026-12-25 已归档并清理 200 张历史 `geo_region_<cc>` 快照表（原 31.81 GiB / 46,876,391 行）；清理后 24 表 / 22.35 GiB；第二轮新增 4 表 → 28 表 / 22.43 GiB；第三轮新增 2 张备份表 → 30 表 / 22.51 GiB（V11）；第四轮新增 4 张中国大陆回滚备份表 → **34 表 / 22.51 GiB**（V12）；**第五轮新增 2 张回滚备份表**（`geo_region_fr_bak_20261225` 34,976 行 / `geo_postal_code_admin2_bak_20261225` 236,586 行）→ **36 表 / 22.52 GiB**（Flyway 至 V13；`geo_postal_code` 增 `admin2_name/admin2_norm`）。

DDL 见 `sql/schema.sql`；交付灌库 SQL 见文档目录 `交付/配置/`；Flyway 迁移在 `platform-bootstrap/src/main/resources/db/migration/`（V9/V10）。
增量：`sql/geo_postal_code_007.sql`（邮编表）、`sql/geo_region_id_seq_global_008.sql`（全局 ID 序列）、`sql/geo_import_batch_009.sql`、`sql/geo_postal_source_010.sql`；`sql/geo_region_street_split_011.sql` 为**未执行草稿**。

### 4.5 邮政编码（GEO-003）

| 项 | 说明 |
|----|------|
| 数据来源 | VN：Địa Chỉ Việt 公开数据（CC BY 4.0，依据 QĐ 2334/QĐ-BKHCN 2025）；JP：日本郵便官方 KEN_ALL（2026-11-25 更新）；**中国大陆：民政部国家地名信息库官方区划 L1–L5（2026-12-25 抓取）+ GeoNames CN 社区邮编（CC BY 4.0，2,352 行）**；其他：GeoNames postal codes（CC BY 4.0，含 admin2：IN 县/ID 市·县） |
| 数据量 | VN 3,321 条（34 省 / 3,321 坊社，全部有邮编）；JP 官方 124,842 条（47 都道府県）；GeoNames 1,713,885 条 / 111 个启用国家（含 CN 2,352）；合计 **1,842,048 条 / 112 国 / 3 源** |
| 对齐 | VN 按 `ma_xa == geo_region.code` 对齐 L3（3,320 按 code + 1 按省码/名称回退）；JP 官方按汉字的都道府県/市区町村/町域直绑 L2/L3/L4（L3 1,719/1,753 直绑、L4 108,895/108,923 直绑，其余继承）；非 VN 见下 |
| 缺失 | VN 官方源 0 缺失；JP 官方仅剩 12 个 L3（L4 全继承覆盖）；城市级（L2/L3/L4 非街道）补全前 548,248/704,621（77.8%）→ 第三轮 666,959/704,621（94.7%）→ 第四轮 670,021/707,830（94.7%）→ **第五轮 670,022/707,830（94.7%，FR 修复 L2 +1）**；中国大陆 3,062/3,209（95.4%，缺 147）；剩余 37,808（含 CN 147）见 `docs/geo/中国大陆行政区划数据_L1-L5_20261225.md`、`docs/geo/多国高保功能测试与修复报告_20261225.md` 与 `城市级邮编覆盖与补全报告.md` |
| 节点绑定（P0-3 + 第三轮补全） | GEONAMES 1,711,533 行：`region_id` **768,802（44.9%）**、`province_region_id` **1,051,672（61.4%）**（第二轮 418,571/888,910；`34_bind_postal_regions.py` + `38_fill_city_postal.py`：同名消歧 5,703 行 + 坐标近邻 344,528 行/28,669 新节点）；悬空 0；备份 `geo_postal_region_bak_20261225_fill` |
| 官方化（P0-3 + 第三轮） | `geo_postal_source` 注册表（V10/V11，3 源）：`VN_DIACHI_2026`（official，priority 100）、`JP_JAPANPOST_2026`（official，priority 110，KEN_ALL）、`GEONAMES`（COMMUNITY，priority 10）；`36` 通用官方 CSV 导入 + `39` JP 官方导入；**未引入未核实官方数据**，剩余 CA/RU/ES/TH/CY/PR 等缺口待逐国官方源 |
| 城市级覆盖审计 | `37_audit_city_postal.py`（只读；L2/L3/L4 直绑/继承/名称回退/子树聚合/缺失；`--sources`/`--binding-backup` 基线对比）；补全前 548,248（77.8%）→ 第三轮 666,959（94.7%）→ 第四轮 670,021/707,830（94.7%）→ **第五轮 670,022/707,830（94.7%，L4 98.2%）**；中国大陆 3,062/3,209（95.4%）；证据 `city_postal_audit_20261225_multi.md` / `city_postal_audit_20261225_cn.md`；**未用省级/任意邮编硬凑** |
| 中国大陆 L1–L5 | `40_fetch_cn_dmfw.py`（国家地名信息库官方接口 452 响应）→ `42_import_cn_admin.py --apply`：**41,909 行**（L1 1 / L2 31 / L3 333 / L4 2,845 / L5 38,699），`CN status=1 max_level=5`；`source='CN_DMFW_2026'`；码 6/9 位、`source_id` 12 位；含和康/和安/两江新区；坐标 L2/L3/L4 3,207 点（GCJ→WGS）+ `geo_region_point` 同步；备份 3 表；`42 --rollback` 已实测
| 中国大陆邮编 | `43_import_cn_postal.py --apply`：GeoNames CN 2,352 行（CC BY 4.0）；匹配官方节点 2,089 行（L4 1,829 / L3 260），263 行仅省级；备份 `geo_postal_code_cn_bak_20261225`；`43 --rollback` 已实测；**社区兜底非官方** |
| 多国 admin2 / FR 修复（第五轮） | `44_backfill_postal_admin2.py`：IN/ID 回填 admin2 **235,017 行**（IN 155,528/155,537；ID 79,489/81,049）；`45_repair_fr_hierarchy.py`：FR L3 **61** 省错挂修复 + **19,970** L4 path 重建（Paris `/75/20006348/30165578/`）；两者备份/回滚/重做闭环（批次 18~23）；V13；IN/ID 城市查询按 admin2 优先（`Kota Bandung/Kota Denpasar/Mumbai`） |
| 缓存 | `platform:geo:postal:*`，L2 TTL 24h；空结果 30s 负缓存；可用管理端 `scope=ALL/COUNTRY` 清理 |
| 详细说明 | 见 [`docs/geo/邮政编号接口与数据覆盖.md`](docs/geo/邮政编号接口与数据覆盖.md) |

### 4.6 数据质量与治理（GEO-004）

| 项 | 说明 |
|----|------|
| 巡检 | `scripts/geo/31_geo_data_audit.py`：层级/path、VN 父级 vs source_id/官方 xa.csv、**中国大陆 L1–L5 开关/节点/新设区划**、ID 全局序列、邮编覆盖（含 CN 社区源）、快照残留；FAIL 非 0 退出 |
| 修复 | `scripts/geo/32_repair_geo_hierarchy.py`：默认 dry-run；`--apply` 建 bak 表 + 事务修复 + 校验；回滚 SQL 打印 |
| 快照归档 | `scripts/geo/33_archive_legacy_snapshots.py`：`--apply` dump+checksum → `--verify` 回放逐表比对 → `--drop-originals`；已归档 200 张至外部目录并校验后 DROP |
| 归档位置 | `/Users/a0000/Downloads/GEO-001/归档备份/20261225/`（`snapshots/` 1.33 GiB gz + manifest + `VERIFY_OK`；层级修复前备份；ID 序列迁移前备份） |
| 修复结果 | 2026-12-25：VN L3 回挂 1,617 行、VN 后代 103,280 行 path 跟随；全表 path 199,187 → 0；VN 官方 3,321/3,321；详细见评审文档 §0.1 |
| 批次台账 | `geo_import_batch`（Flyway V9 / `sql/geo_import_batch_009.sql`）；`30/32/34/36 --apply` 自动记 RUNNING→SUCCESS/FAILED、行数、备份引用、错误；保留失败批次供追溯（绑定批次 1~3 FAILED、4 SUCCESS；见评审文档 §0.2 事故与回滚） |
| Flyway | Flyway 10.10.0 + `flyway-mysql`；`baseline-on-migrate=true`、基线 8；V9（批次+全局序列）、V10/V11（来源注册表）、V12（CN 启用）、**V13（邮编 admin2 列/索引）** 均已应用；`flyway_schema_history`=6 条（baseline 8 + V9~V13）；`PLATFORM_FLYWAY_ENABLED=false` 可关 |
| 非 VN 绑定 | `34_bind_postal_regions.py`（dry-run/`--apply`；备份 `geo_postal_region_bak_20261225`；只写 `province_region_id`/`region_id`）；结果见 §4.5 |
| 官方源 | `geo_postal_source` + `36_import_official_postal.py`（须先登记 official=1；CSV 表头 `postal_code,city_name,province_name[,latitude,longitude,source_id]`） |
| 街道拆表评估 | `35_plan_street_split.py`（只读）：`geo_region` 10,110,296 = 街道 9,402,052 + 行政/居民点 708,244；非街道子节点挂街道 = 0；`geo_region_l5` 35,936,244；**未执行迁移**，方案见 `docs/geo/街道拆表迁移方案.md` |
| CI 数据门禁 | `scripts/ci/geo_data_gate.sh --offline/--live/--all`（live 调 31）；`.github/workflows/ci.yml`、`geo-data-audit.yml`（self-hosted `geo-data` runner + secrets） |
| 第三轮补全 | `39_import_jp_official_postal.py --apply`（batch 6，124,842 行，备份 `geo_postal_jp_bak_20261225`）；`38_fill_city_postal.py --apply`（batch 7，350,231 行，备份 `geo_postal_region_bak_20261225_fill`）；回滚 SQL 见报告 §4 |
| 最终巡检 | 2026-12-25 第五轮后：**21 项 PASS / 0 FAIL / 1 WARN**（带 `--vn-csv`；gate 默认 20 项）——`cn.admin`、`geo.fr`（FR 101/101 挂 L2、Paris path 正确）、`postal.admin2`（IN 155,528 / ID 79,489）、`postal.jp.official`、`postal.source.registry`、`postal.bind.refs` 悬空 0、`postal.cn` 2,352 行/2,089 绑定；`postal.global` 112/228；证据 `docs/geo/data_audit_20261225_multi.txt`；库 **36 表 / 22.52 GiB** |
| 批次台账 | `geo_import_batch` **1~23**：1~3 绑定失败、4 成功、5 JP `license` 超长 FAILED（修正后 6 成功）、6~7 成功（JP/补全）、8~17 中国大陆测试/回滚/重导闭环（最终 16 区划 + 17 邮编）、**18~20 FR 层级修复 apply/rollback/apply；21~23 admin2 回填 apply/rollback/apply（均实测回滚后重做）** |
| 中国大陆数据/回滚 | 官方 DMFW 快照 41,908 行 + 坐标/拼音快照 + GeoNames CN 邮编；回滚：`43 --rollback` → `42 --rollback`（删 CN 空间点/区划、恢复 country/seq）；备份 4 表；详见 `docs/geo/中国大陆行政区划数据_L1-L5_20261225.md` 与 `scripts/geo/data/cn_admin/SOURCE.md` |

### 4.7 可观测性与 OpenAPI（P1-4）

| 项 | 说明 |
|----|------|
| Actuator | `management.endpoints.web.exposure.include`：默认/本地 `health,info,metrics,prometheus`；online 仅 `health,prometheus`；`show-details: never` |
| 自定义指标（`GeoMetrics`） | `geo_api_requests_total{controller,result}`、`geo_api_duration_seconds`（sum/count/max）、`geo_cache_requests_total{layer,result}`（L1/L2/L3/singleflight 等）、`geo_rate_limit_requests_total{bucket,result}`、`geo_reverse_requests_total{source}` |
| 健康检查 | `GET /actuator/health` → `{"status":"UP"}`（本地已验证） |
| OpenAPI | springdoc 2.6.0：聚合 **51 paths / 55 操作**；**分组** `/v3/api-docs/api`（10 paths / 10 操作）与 `/v3/api-docs/admin`（41 paths / 45 操作）；Swagger UI 顶部「Select a definition」下拉切换；**接口/字段说明全量补全（第 6 轮）**：16 个中文业务 Tag（替代 `*-controller`）、55 接口 summary+description、97 参数、20 请求体、75 Schema / 417 字段全部中文说明+示例；`OpenApiConfig` 元信息 `Platform GEO API 1.0.0` + `resultWrapperSchemaCustomizer`（泛型 `ResultXxx.data` → `allOf+description`）；`PostalCodeVO` 含 `admin2Name`；`RegionType` 增 `MUNICIPALITY/PREFECTURE/TOWNSHIP`；快照 `docs/geo/openapi.*` 已更新（51 paths）；详见 [`docs/geo/Swagger接口文档完善说明_20261225.md`](docs/geo/Swagger接口文档完善说明_20261225.md) |
| 开关 | `springdoc.api-docs.enabled=${PLATFORM_OPENAPI_ENABLED:true}`；online 默认 `false`；`show-actuator: false` |
| 快照 | `docs/geo/openapi.json` / `openapi.yaml`（2026-12-25 本机 test 启动生成）；online 开启会暴露全部管理与用户接口文档，仅内网/受控环境开启 |
| 指标验证 | 本机调用 countries/children/search/postal/reverse 后 Prometheus 出现 `geo_api_requests_total`、`geo_cache_requests_total`（L1/L2/L3 命中/回源）、`geo_rate_limit_requests_total`、`geo_reverse_requests_total{source="local"}` |

> 安全提示：`/actuator/**` 不受 `GeoIpRateLimitFilter`/`GeoAccessAspect` 约束，生产仅允许内网/监控采集访问；`/swagger-ui.html` 与 `/v3/api-docs` online 默认关闭。

### 4.8 前端工程（P1-5）

| 项 | 说明 |
|----|------|
| 工程 | `frontend/`（Vite 8 + 原生 JS/HTML；Node ≥24；`package-lock.json` 锁定 16 包；`npm ci && npm run check` 13 项断言通过） |
| 构建 | `npm run build` → 直接输出 `platform-bootstrap/src/main/resources/static`（`emptyOutDir`、`target es2017`、`publicDir=public`）；输出 25 文件 / 1.17 MB（原 1.3 MB，-7.1%）；构建确定性（两次干净构建 25 文件 sha256 一致） |
| picker | **canonical = `api/geo-picker.js`（v1.1.7）**；`-1.1.7.js`、`-1.1.6.js` 字节一致兼容别名；`1.1.3`/`1.1.4` 已删除（404）；`api/geo-picker.html` 加载 canonical 并断言版本 1.1.7 |
| 保留页面 | `/admin/`（14 页 legacy 管理端，公共 `http/dict/pager.js` 经 Vite 压缩）、`/api/picker`（302→`/api/geo-picker.html`）、`/api/validator` 与 `/geo-validator.html`（外部 hash 资源 `assets/geo-validator-*.{js,css}`）、`/assets/*` 内容哈希可长期缓存 |
| 验证 | 本地 `npm run preview`（4173）+ 后端冒烟：`/admin/`、`/admin/login.html`、12 个 `admin/pages/*.html`、picker 全部别名、validator、assets 均 200；1.1.3/1.1.4=404；`StaticNoCacheFilter` 覆盖 picker/validator/API 入口，避免旧 JS 缓存 |
| 限制 | 管理端 14 页仍为 legacy 内联脚本（原样复制、未模块化）；`echarts.min.js` 1 MB；前端构建不随 Maven 自动执行（需 `npm run build` 后提交静态产物；Maven 打包前须 `clean`，见 §11） |

---

## 5. 环境与配置

| Profile | 用途 | 鉴权 | 限流 fail-closed | 说明 |
|---------|------|------|------------------|------|
| `test`（默认） | 本地联调 | 默认关 | 否 | 可打 DEBUG SQL |
| `online` | 预发/生产 | **开**（DB Token） | **是** | Mapper 关闭 DEBUG |
| `prod` | 兼容旧名 | 同 online | 同 online | `spring.profiles.group.prod: online` |
| `dev` | 薄配置/兼容 | — | — | 建议迁移到 `test` |

启动示例：

```bash
# 本地 test
mvn -pl platform-bootstrap -am spring-boot:run

# 生产/预发（先执行 sql/platform_access.sql 或全量 schema）
export MYSQL_URL='jdbc:mysql://...'
export MYSQL_USER=...
export MYSQL_PASSWORD=...
export REDIS_HOST=...
java -jar platform-bootstrap/target/platform-bootstrap-*.jar --spring.profiles.active=online
# 签发 Token（无需鉴权）：
# curl -s -X POST http://host:8088/api/platform/v1/auth/token/issue \
#   -H 'Content-Type: application/json' -d '{"clientCode":"crm"}'
```

常用配置键（`platform.geo.*`）：

| 键 | 含义 | 建议 |
|----|------|------|
| `cache.redis-enabled` | 是否启用 L2 | online=true |
| `cache.jitter-seconds` | TTL 抖动上限 | online 可加大（如 600） |
| `cache.negative-ttl-seconds` | 负缓存 TTL | 默认 30 |
| `cache.tree-max-rows` | 树查询最大行数（允许恰好等于上限；> 上限拒绝） | yml 默认 20000；online 200000 |
| `cache.tree-country-max-depth` | 国家级根最大 depth | 默认 4（1~5）；test 可设 5 |
| `cache.tree-default-depth` | 未显式传 `depth` 时的默认深度 | 默认 3（1~5）；运行时配置中心可调 |
| `rate-limit.enabled` | **限流独立开关** | true / false |
| `rate-limit.default-interval-ms` | 普通接口间隔 | 1000 |
| `rate-limit.tree-interval-ms` | tree 间隔 | 2000 |
| `rate-limit.trust-forwarded-headers` | 是否信 XFF | 仅可信网关后开 |
| `rate-limit.fail-closed` | Redis 宕是否拒绝 | online=true |
| `auth.enabled` | **鉴权独立开关** | online 必 true |
| `auth.redis-token-sync-enabled` | Issue 锁 + Redis `valid:{hash}` | 默认 true，需 Redis |
| `auth.issue-lock-seconds` | Issue 分布式锁 TTL | 默认 30 |
| `access-log.stat-enabled` | 调用统计落库 | 默认 true |
| `admin.bootstrap-password` | 首次启动种子管理员密码 | 本地 test 默认 `admin`（仅本地，启动告警）；online/prod 默认空=不种子，须 `PLATFORM_ADMIN_BOOTSTRAP_PASSWORD` 注入 ≥8 位强密码，弱默认直接拒绝启动 |

IP 定位配置（`platform.geo.ip.*`，GEO-004 高保）：

| 键 / 环境变量 | 默认 | 说明 |
|---------------|------|------|
| `ip.enabled` / `PLATFORM_IP_ENABLED` | `true` | 关闭后 IP 接口返回 50201 |
| `ip.provider` / `PLATFORM_IP_PROVIDER` | `ip-api` | `ip-api` 或 `ipinfo`；可改为自建兼容网关（base-url） |
| `ip.base-url` / `PLATFORM_IP_BASE_URL` | `http://ip-api.com/json/` | ipinfo 用 `https://ipinfo.io/` |
| `ip.timeout-ms` / `PLATFORM_IP_TIMEOUT_MS` | `3000` | 上游超时（≤15000） |
| `ip.api-key` / `PLATFORM_IP_API_KEY` | 空 | ipinfo token / ip-api key（可选） |
| `ip.fallback-enabled` / `PLATFORM_IP_FALLBACK_ENABLED` | `true` | 主源失败自动回退另一公开源（ip-api ↔ ipinfo） |

迁移 / 文档 / 监控开关：

| 配置/环境变量 | 默认 | 说明 |
|---------------|------|------|
| `spring.flyway.enabled` / `PLATFORM_FLYWAY_ENABLED` | `true` | 启动时 baseline 8（已有手工库）+ V9/V10；线上可关 |
| `springdoc.api-docs.enabled` / `PLATFORM_OPENAPI_ENABLED` | `true`；online `false` | `/v3/api-docs` 与 `/swagger-ui.html` |
| `management.endpoints.web.exposure.include` | 本地 `health,info,metrics,prometheus`；online `health,prometheus` | Actuator 暴露面；仅内网可达 |
| `management.endpoint.health.show-details` | `never` | 不暴露组件细节 |
---

## 6. 快速开始

```bash
# 0) 前端静态产物（可选；仓库已含构建产物；改前端后执行）
cd frontend && npm ci && npm run build && npm run check && cd ..

# 1) 建库（或使用交付 ddl）
mysql -u platform -p platform < sql/schema.sql
#    已有旧库（001~008）可直接启动：Flyway baseline 8 后自动应用 V9/V10

# 2) 灌数据（离线脚本或交付 DML；应用内无导入接口）
#    参见 scripts/geo/README.md
#    灌库后清缓存：
#    redis-cli --scan --pattern 'platform:geo:*' | xargs redis-cli DEL

# 3) 确认 application-test.yml / 环境变量中的 MySQL、Redis

# 4) 启动（若刚改过前后端/静态资源，务必 clean 避免 target/classes 残留）
mvn -pl platform-bootstrap -am clean package -DskipTests
# 或开发模式：mvn -pl platform-bootstrap -am spring-boot:run
# 默认 profile=test，端口 8088；启动日志应见 Flyway 基线/迁移与 Started PlatformApplication

# 5) 闸门与接口文档
PYTHON=/usr/bin/python3 scripts/ci/geo_data_gate.sh --all   # 离线语法 + 实库巡检（31 号）
curl -s http://127.0.0.1:8088/actuator/health
curl -s http://127.0.0.1:8088/v3/api-docs | head
# 浏览器： http://localhost:8088/swagger-ui.html

# 6) 高保功能本地自测（需服务已启动；只读 HTTP，test 默认无需 token；online 加 --token）
/usr/bin/python3 scripts/ci/smoke_high_trust_local.py
# 覆盖：A 部署/OpenAPI/Swagger 双分组+文档说明完整性(9) + B IP→详细地址+邮编(8) + C 国家/城市/区划→邮编(19)
#       + D 反查回归(3) + E 多国重点 VN/IN/ID/欧洲(14 组) = 53 项（50 PASS / 0 FAIL / 3 INFO）
# 结果存档：docs/geo/multi_country_self_test_20261225.txt
```

**页面入口（随 bootstrap 启动）：**

| 页面 | URL |
|------|-----|
| API 调试器 | http://localhost:8088/api/validator |
| 地区选择器 | http://localhost:8088/api/picker |
| `/api/` | 同调试器 |
| 管理控制台 | http://localhost:8088/admin/ |
| Swagger UI | http://localhost:8088/swagger-ui.html （online 默认关闭） |

> 中台基座（GitLab `middle-platform`）迁移/生产部署：见 [`docs/deploy/中台基座迁移与部署规划_20261225.md`](docs/deploy/中台基座迁移与部署规划_20261225.md) 与 [`script/deploy/README.md`](script/deploy/README.md)；产线环境变量从 `script/deploy/prod.env.example` 复制（`prod.env` 不入库）。

冒烟示例（test 默认无鉴权）：

```bash
curl -s 'http://127.0.0.1:8088/api/geo/v1/countries?lang=zh&keyword=VN' | head
curl -s 'http://127.0.0.1:8088/api/geo/v1/regions/children?parentId=240&lang=zh' | head
curl -s 'http://127.0.0.1:8088/api/geo/v1/regions/tree?countryCode=VN&depth=3&lang=zh' | head
# 邮编：国家 + 城市（或 regionId；见 docs/geo/邮政编号接口与数据覆盖.md）
curl -sG 'http://127.0.0.1:8088/api/geo/v1/postal-codes' \
  --data-urlencode 'countryCode=VN' --data-urlencode 'city=Ba Đình' | head
# 高保功能：IP → 经纬度 → 详细地址（含邮编，address.postcode + postalCode/postcodes）
curl -sG 'http://127.0.0.1:8088/api/geo/v1/geocode/ip' \
  --data-urlencode 'ip=8.8.8.8' --data-urlencode 'lang=zh' | head
# 经纬度反查（含邮编）
curl -sG 'http://127.0.0.1:8088/api/geo/v1/geocode/reverse' \
  --data-urlencode 'lat=21.0314718' --data-urlencode 'lon=105.8407847' --data-urlencode 'lang=zh' | head
```

online 需先签发再带头：

```bash
TOKEN=$(curl -s -X POST 'http://127.0.0.1:8088/api/platform/v1/auth/token/issue' \
  -H 'Content-Type: application/json' -d '{"clientCode":"crm","clientName":"CRM"}' \
  | python3 -c "import sys,json; print(json.load(sys.stdin)['data']['token'])")
curl -s -H "X-Platform-Token: $TOKEN" \
  'http://127.0.0.1:8088/api/geo/v1/countries?lang=zh'
# 或 Authorization: Bearer <token>
```

---

## 7. HTTP API

统一响应：`{ "code": 0, "message": "success", "data": ... }`  
业务错误码见 `ErrorCode`（如 40000 参数、40001 父不存在、40029 限流、40100 未授权）。

| 方法 | 路径 | 主要参数 | 说明 |
|------|------|----------|------|
| POST | `/api/platform/v1/auth/token/issue` | `clientCode`*, `clientName` | **无需鉴权**签发长效 Token；再调即换新并吊销旧值 |
| GET | `/api/geo/v1/countries` | `lang`, `keyword` | 国家列表；keyword 禁 `%`/`_` |
| GET | `/api/geo/v1/regions/children` | `parentId`*, `lang` | 直属子级；父不存在 → 40001 |
| GET | `/api/geo/v1/regions/tree` | `countryCode`*, `rootId`, `depth`, `lang` | depth 缺省走 `tree-default-depth`（默认 3），范围 1~5；国家级封顶见 `tree-country-max-depth`；显式 `rootId` 可下钻 5；超 `tree-max-rows` 拒绝 |
| GET | `/api/geo/v1/regions/{id}/path` | `lang` | 国家→…→当前祖先链 |
| GET | `/api/geo/v1/regions/search` | `keyword`*, `countryCode`*, `level`, `limit`, `lang` | 前缀匹配；keyword≥2；limit 1~100，默认 20 |
| GET | `/api/geo/v1/postal-codes` | `countryCode`*, `city`, `regionId`, `limit` | `city` 与 `regionId` 至少一个；返回邮编列表（一城多码）；limit 默认 20、范围 1~100；`regionId` 支持 L1~L5（L3/L4/L2 含子树聚合兜底；**L5 先继承父 L4 直绑**，如 CN 大兴区→兴丰街道 102600） |
| GET | `/api/geo/v1/geocode/reverse` | `lat`*, `lon`/`lng`*, `lang`, `countryCode` | 经纬度反查（本库近邻 + Nominatim 兜底）；返回 `display_name`、`address`（含 `postcode`）、`postcode`、`postcodes`；**CN 传 `countryCode=CN` 可到 L4 区县（15km 兜底）**；`geo_region_point` 已含 CN 3,207 点 |
| GET | `/api/geo/v1/geocode/ip` | `ip`（公网 IPv4/IPv6；缺省取 remoteAddr）, `lang` | **高保功能**：IP→经纬度→详细地址+邮编；返回 `latitude/longitude`、`displayName`、`address.postcode`、`postalCode`、`postcodes`、`source`；私网/非法 IP→40004，上游失败→50201 |
| POST | `/api/geo/v1/report/missing` | JSON（缺省上报） | 用户侧缺省区划上报（GEO-002） |

\* 必填。`lang`：`local`（默认）/ `en` / `zh`。

**限流：** `platform.geo.rate-limit.enabled` 独立开关；同 IP 默认约 1 qps，tree 约 0.5 qps；超限 HTTP **429**。  
**鉴权：** `platform.geo.auth.enabled` 独立开关；开启后 geo 接口需 DB Token（`X-Platform-Token` / Bearer）；失败 **401**。  
**缓存：** `search` 结果短缓存 2 分钟（空结果 30s 负缓存），写操作后按国清 `search:{CC}:*` 并清本地 L1；`tree` 截断以 `LIMIT maxRows+1` 探测。

**统计与观测：** `@GeoApi` 切面异步写入 `platform_api_access_stat`（应用/时间/接口/参数/成败），并上报 `geo_api_requests_total`/`geo_api_duration_seconds`；缓存/限流/反查指标见 §4.7。
**契约：** 完整请求/响应 schema 见 `docs/geo/openapi.yaml`（或运行期 `/v3/api-docs`）；用户侧契约在 `platform-api`（JDK 8 可编译）。
---

## 8. 单元测试

各业务模块已补充 Mockito 单测（**不使用 PowerMock**：JDK 21 不兼容）。

```bash
mvn test
```

当前 **33 个测试类、169 个用例**：`169 tests, 0 failures, 0 errors, 1 skipped`（`GeoDataMigrationsTest` 无 Docker 时由 `@Testcontainers(disabledWithoutDocker=true)` 跳过；有 Docker 的 CI 会跑 MySQL 8 容器：baseline 8 → V9~V13 → 幂等 → 台账/来源/CN 开关/admin2 列断言）。GEO-003 新增 `PostalCodeNormalizerTest`、`GeoPostalCodeCacheTest`、`GeoPostalCodeControllerTest`；GEO-004 新增 `RegionIdAllocatorTest`、`GeoAdminStartupGuardTest`，扩展 `GeoDataCacheTest`（search 缓存/树边界/树默认深度）；第二轮新增 `GeoApiContractTest`、`AdminApiBoundaryTest`、`GeoDataMigrationsTest`，扩展 `GeoIpRateLimitFilterTest`/`GeoDataCacheTest`；第三轮新增 `GeoIpClientTest`、`IpLocationServiceTest`、`ReversePostcodeEnrichTest`，扩展 `GeoGeocodeControllerTest`/`GeoServiceImplTest`（L4 直绑/L3 子树/L2 子树）/`GeoPostalCodeCacheTest`/`GeoCacheKeysTest`；第四轮扩展 `GeoServiceImplTest`（L5 继承父 L4）、`GeoDataMigrationsTest`（V12/CN 启用）；第五轮新增 `OpenApiGroupsTest`，扩展 `StreetUpwardMatcherTest`（跨阶段/同省/距离/整词）、`GeoPostalCodeCacheTest`（IN/ID admin2）、`GeoServiceImplTest`（admin2 映射/搜索兜底）、`PostalCodeNormalizerTest`（印尼前缀）、`GeoDataMigrationsTest`（V13）；**第六轮新增 `OpenApiDocumentationTest`**（55 操作/51 paths、接口/参数/请求体/75 Schema/417 字段说明/16 中文 Tag/关键字段抽查，读取 `docs/geo/openapi.json` 快照）；`RegionType` 增 `MUNICIPALITY/PREFECTURE/TOWNSHIP`。

| 模块 | 覆盖重点 |
|------|----------|
| `platform-common` | `LangUtil`、`Result`、`ErrorMessages` |
| `platform-geo-service` | `PathUtil`、`GeoCacheKeys`、`TieredCache`、`GeoDataCache`、`GeoServiceImpl`（L4 直绑/L3/L2 子树/**L5 继承父 L4**）、`AccessTokenService`、`PostalCodeNormalizer`、`GeoPostalCodeCache`（含子树）、`RegionIdAllocator`、`GeoIpClient`、`IpLocationService`、`ReverseGeocodeService`（**CN L4 区县 15km 兜底**）、`ReversePostcodeEnrichTest` |
| `platform-geo-web` | `GeoController`、`GeoPostalCodeController`、`GeoGeocodeController`、`TokenIssueController`、`GeoApiContractTest`（纯 Mockito，不启容器） |
| `platform-geo-admin` | `AdminApiBoundaryTest`（管理端不标 `@GeoApi`、全部 `/admin/` 路径、不绕过鉴权边界） |
| `platform-bootstrap` | IP 限流 Filter（含路径边界）、GeoAccessAspect、启动门禁（auth + admin 弱默认 fail-fast）、`GeoDataMigrationsTest`（Testcontainers） |

风格：`@ExtendWith(MockitoExtension.class)` + `@Mock` / `@InjectMocks`。

---

## 9. 数据灌入与脚本

应用**不提供**在线导入接口。离线 ETL 见：

- 仓库内：[`scripts/geo/README.md`](scripts/geo/README.md)
- 交付 SQL：`Documents/AICoding/GEO-001/交付/配置/`（ddl + country/region DML）
- 邮编导入：`scripts/geo/30_import_postal_codes.py`（VN 官方 2025 新邮编 + GeoNames；dry-run/--apply，详见脚本头注释）
- 数据治理：`scripts/geo/31_geo_data_audit.py`（巡检）、`32_repair_geo_hierarchy.py`（层级修复）、`33_archive_legacy_snapshots.py`（快照归档/校验/清理）
- 第二轮新增：`34_bind_postal_regions.py`（非 VN 邮编节点绑定，默认 dry-run/`--apply` 备份+批次台账）、`35_plan_street_split.py`（街道拆表只读评估）、`36_import_official_postal.py`（官方源 CSV 导入框架）、`geo_batch.py`（批次台账辅助）
- 第三轮新增：`37_audit_city_postal.py`（L2/L3/L4 城市级覆盖审计，支持基线还原）、`38_fill_city_postal.py`（同名消歧 + 坐标近邻 + 省级回填补全）、`39_import_jp_official_postal.py`（日本郵便 KEN_ALL 官方导入并直绑 JP 节点）；数据变更与回滚见 `docs/geo/城市级邮编覆盖与补全报告.md`
- 第四轮新增（中国大陆）：`40_fetch_cn_dmfw.py`（民政部国家地名信息库官方 L1–L5 抓取/快照）、`41_extract_cn_coords.py`（xiangyuecn ok_geo 坐标/拼音快照，GCJ-02）、`42_import_cn_admin.py`（L1–L5 导入 + 坐标转换 + 空间点同步 + 备份/回滚/批次）、`43_import_cn_postal.py`（GeoNames CN 社区邮编匹配绑定 + 备份/回滚/批次）；数据快照/来源见 `scripts/geo/data/cn_admin/SOURCE.md`
- 第五轮新增（多国/欧洲）：`44_backfill_postal_admin2.py`（GeoNames allCountries → IN/ID admin2 回填 + ID 省名 norm + 备份/回滚/批次）、`45_repair_fr_hierarchy.py`（FR 省→大区 61 处错挂修复 + L4 path 重建 + 备份/回滚/批次）；多国高保自测扩展见 `scripts/ci/smoke_high_trust_local.py`，报告 `docs/geo/多国高保功能测试与修复报告_20261225.md`
- CI 数据门禁：`scripts/ci/geo_data_gate.sh --offline/--live/--all`；工作流 `.github/workflows/ci.yml`（单测 + 前端 check + 离线门禁）、`geo-data-audit.yml`（self-hosted `geo-data` runner 每周/手动巡检真实库）
- 批次记录：`geo_import_batch`（`30/32/34/36 --apply` 自动写）；本次绑定失败批次 1~3 与成功批次 4 均保留，说明见 [`docs/geo/项目结构评审与改进建议.md`](docs/geo/项目结构评审与改进建议.md) §0.2

数据来源署名：countries-states-cities-database（ODbL）；L4/L5 等扩展可含 GeoNames 等来源，以脚本注释为准。
邮编数据署名：Địa Chỉ Việt（CC BY 4.0，VN）；GeoNames postal codes（CC BY 4.0，其他）。

---

## 10. 相关文档

| 文档 | 位置 |
|------|------|
| 项目结构评审与改进建议（含数据质量核查与 2026-12-25 实施结果） | [`docs/geo/项目结构评审与改进建议.md`](docs/geo/项目结构评审与改进建议.md) |
| 邮政编码接口与数据覆盖报告 | [`docs/geo/邮政编号接口与数据覆盖.md`](docs/geo/邮政编号接口与数据覆盖.md) |
| **多国高保功能测试与修复报告（Swagger 分组/VN/IN/ID/欧洲/FR 层级/admin2/回滚/限制）** | [`docs/geo/多国高保功能测试与修复报告_20261225.md`](docs/geo/多国高保功能测试与修复报告_20261225.md) |
| **Swagger 接口说明与字段说明完善（16 中文 Tag/55 接口/97 参数/20 请求体/75 Schema/417 字段）** | [`docs/geo/Swagger接口文档完善说明_20261225.md`](docs/geo/Swagger接口文档完善说明_20261225.md) |
| **邮编缺口分析与补全方案（116 国无数据：71 可补/45 待核验；95 国节点缺口；阶段 A~D + OSM 试点）** | [`docs/geo/邮编缺口分析与补全方案_20261225.md`](docs/geo/邮编缺口分析与补全方案_20261225.md) |
| **中台基座迁移与部署规划（GitLab `middle-platform/platform`、CI runner、镜像/Compose/JAR、22.5GiB 数据迁移、回滚）** | [`docs/deploy/中台基座迁移与部署规划_20261225.md`](docs/deploy/中台基座迁移与部署规划_20261225.md) |
| **中国大陆行政区划 L1–L5 与邮编接入报告（官方 DMFW/坐标/社区邮编/回滚/限制）** | [`docs/geo/中国大陆行政区划数据_L1-L5_20261225.md`](docs/geo/中国大陆行政区划数据_L1-L5_20261225.md) |
| 中国大陆数据快照与来源（SHA-256/许可/已知边界） | [`scripts/geo/data/cn_admin/SOURCE.md`](scripts/geo/data/cn_admin/SOURCE.md) |
| **城市级邮编覆盖与补全报告（高保功能/IP/补全前后/剩余缺口/回滚）** | [`docs/geo/城市级邮编覆盖与补全报告.md`](docs/geo/城市级邮编覆盖与补全报告.md) |
| 城市级审计基线与补全后 | [`docs/geo/city_postal_audit_before_20261225.md`](docs/geo/city_postal_audit_before_20261225.md)、[`docs/geo/city_postal_audit_20261225.md`](docs/geo/city_postal_audit_20261225.md)、[`docs/geo/city_postal_audit_20261225_cn.md`](docs/geo/city_postal_audit_20261225_cn.md) |
| 中国大陆抓取/导入/审计证据 | [`docs/geo/cn_dmfw_fetch_20261225.txt`](docs/geo/cn_dmfw_fetch_20261225.txt)、[`docs/geo/cn_admin_import_20261225.txt`](docs/geo/cn_admin_import_20261225.txt)、[`docs/geo/cn_postal_import_20261225.txt`](docs/geo/cn_postal_import_20261225.txt)、[`docs/geo/data_audit_20261225_cn.txt`](docs/geo/data_audit_20261225_cn.txt) |
| 多国/欧洲测试与修复证据（第五/六轮） | [`docs/geo/multi_country_self_test_20261225.txt`](docs/geo/multi_country_self_test_20261225.txt)、[`docs/geo/swagger_groups_20261225.txt`](docs/geo/swagger_groups_20261225.txt)、[`docs/geo/swagger_docs_completeness_20261225.txt`](docs/geo/swagger_docs_completeness_20261225.txt)、[`docs/geo/eu_hierarchy_and_admin2_repair_20261225.txt`](docs/geo/eu_hierarchy_and_admin2_repair_20261225.txt)、[`docs/geo/data_audit_20261225_multi.txt`](docs/geo/data_audit_20261225_multi.txt)、[`docs/geo/city_postal_audit_20261225_multi.md`](docs/geo/city_postal_audit_20261225_multi.md) |
| 街道拆表迁移方案 / 评估输出（未执行） | [`docs/geo/街道拆表迁移方案.md`](docs/geo/街道拆表迁移方案.md)、[`docs/geo/street_split_assessment_20261225.txt`](docs/geo/street_split_assessment_20261225.txt) |
| OpenAPI 契约快照（51 paths，含 `/geocode/ip`） | [`docs/geo/openapi.yaml`](docs/geo/openapi.yaml)、[`docs/geo/openapi.json`](docs/geo/openapi.json) |
| 前端工程说明 | [`frontend/README.md`](frontend/README.md) |
| 数据/证据索引（备份、审计、绑定、归档 manifest/sha256） | [`docs/geo/README.md`](docs/geo/README.md) |
| 需求分析 | `Documents/AICoding/GEO-001/需求分析/` |
| 概要设计 | `Documents/AICoding/GEO-001/设计/统一概要设计-platform-geo.md` |
| 后端用例 / 功能测试 / 性能安全复审 | `Documents/AICoding/GEO-001/测试/`、`交付/测试/` |
| 分支记录 | `Documents/AICoding/GEO-001/分支记录.md` |

---

## 11. 构建与产物

```bash
mvn -pl platform-bootstrap -am clean package -DskipTests
# 产物：platform-bootstrap/target/platform-bootstrap-1.0.0-SNAPSHOT.jar
```

版本：`1.0.0-SNAPSHOT`（父 POM `com.caopan:platform`）。

**注意（前端产物与 Maven 清理）**：`frontend` 构建直接写入 `platform-bootstrap/src/main/resources/static`；Maven 增量构建不会删除 `target/classes/static` 中已删除的旧文件（例如已移除的 picker 1.1.3/1.1.4），因此**改动静态资源或拉取新代码后请 `mvn clean package`**（本机已 clean 重建验证 1.1.3/1.1.4 返回 404）。

---

## 12. 已知限制与后续（截至 2026-12-25）

- **未执行数据迁移**：行政区划/街道拆表（`geo_region` 940 万街道 + `geo_region_l5` 3,594 万）仅完成评估与方案，需迁移窗口 + 应用切读；`sql/geo_region_street_split_011.sql` 为草稿。
- **城市级邮编（第五轮后）**：L2/L3/L4 有效覆盖 **670,022/707,830（94.7%）**，剩余 **37,808**：无源国家 20,971 + 源缺口 16,837（含中国大陆 147；CA 4,860、RU 2,727、PR 902、ES 862、TH 766、CY 618、MA 494、FR 423 等）；**启用 228 国中有邮编数据 112 国、无数据 116 国**（旧 118 含未启用 SG/PN）；116 国中 71 国有邮编体系可补、45 国无邮编格式待核验；RU 43,538 行未绑定、CA 源仅 1,657 行——详见 [`邮编缺口分析与补全方案_20261225.md`](docs/geo/邮编缺口分析与补全方案_20261225.md)；VN/JP 官方源已入，其他缺口国家待逐国官方源/坐标/别名补齐；**未用省级/任意邮编硬凑**，若需省级近似兜底需产品确认并显式标记。
- **多国重点（第五轮）**：IN 反查 Bengaluru 落点 Karnataka + 560027（本库 L3 旧称 `Bangalore Urban`）；ID `geo_region` 仅到 L4；EU 英文旧称不映射（用本地名 München/Genève/København/Wien/Praha/Warszawa/Bruxelles/Lisboa 等）；GR 无 GeoNames 邮编；IE/DK/FI/NL 源稀疏；NL `Rotterdam` 首条 2761 属源数据；GB/DE/IT/ES 既有层级与同名 ward 见报告 §7；外部 Nominatim/ip-api 依赖生产建议自建。
- **中国大陆（2026-12-25 接入）**：官方区划 L1–L5 已全量（41,909 行）；L5 无坐标（反查到 L4 区县，IP 可到区县）；8 个 L4 叶子官方无乡级（三亚 4 区/三沙 2 区/龙港/金门）；和康县/和安县无坐标；邮编为 GeoNames 社区源（2,352 行，覆盖 L2–L4 95.4%，缺 147：北京/上海部分市辖区、青甘藏等；非官方）；CN 混合层级（直辖市 L2→L4、省直辖县 L2→L4、直筒子市 L3→L5）；`name_en` 暂空；港澳台由 HK/MO/TW 独立条目承载；详见 `docs/geo/中国大陆行政区划数据_L1-L5_20261225.md` §8。
- **IP 定位**：为城市级估算（非 GPS/街道级）；默认使用公开免费源 ip-api（HTTP，备选 ipinfo HTTPS），生产建议配置自有 key/自建代理/商业 SLA 并遵守条款；私网/保留 IP 与非法 IP 返回 40004；`/geocode/ip` 与 `/geocode/reverse` 受同一限流桶（默认 1qps；test 100ms）。
- **契约/模块**：管理端请求/响应 DTO 与 `GeoAdminService` 契约仍在 service；服务层按 `admin/report/access` 拆 Maven 模块、SDK 补上报/反查/管理端待续。
- **缓存键**：`GeoCacheKeys` 与 `GeoCacheKeyType` 仍需人工同步（单点化未做）。
- **安全**：`AdminAuthFilter` 兼容 `X-Admin-Secret` 分支仍在；本地 test 默认管理员口令仍为 `admin/admin`（启动告警）；生产需改强口令（online 弱默认 fail-fast）。
- **可观测性**：指标已接但缺 trace id、慢查询、告警与看板；`/actuator/**` 不受限流/鉴权过滤，只应内网可达。
- **CI 真实库巡检**：`geo-data-audit.yml` 需带 `geo-data` 标签的 self-hosted runner 与 `MYSQL_*` secrets；GitHub 托管 runner 无真实库，仅跑单测/前端/离线门禁。
- **前端**：管理端 14 页仍为 legacy 内联脚本；`echarts.min.js` 1 MB；旧 picker 文件名 1.1.3/1.1.4 外部硬编码将 404。
- **数据资产**：`geo_region_point` 仅 VN 且含 15,990 孤儿点待重建；`geo_region_l5` 35.9M 行仍独立；冷热分离/只读副本未做。
