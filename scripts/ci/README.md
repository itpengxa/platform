# CI / 数据门禁（GEO-004）

| 命令 | 作用 | 依赖 |
|------|------|------|
| `scripts/ci/geo_data_gate.sh` | 离线门禁：治理脚本 py_compile、必需 SQL/迁移/OpenAPI/文档存在性 | Python 3 |
| `scripts/ci/geo_data_gate.sh --live` | 实时数据巡检（调用 `scripts/geo/31_geo_data_audit.py`；PASS=0，FAIL 非 0） | Python 3 + `pymysql` + 可读的 `platform` 库 |
| `scripts/ci/geo_data_gate.sh --city` | 城市级 L2/L3/L4 邮编覆盖审计（调用 `scripts/geo/37_audit_city_postal.py`，只读） | 同上 |
| `scripts/ci/geo_data_gate.sh --all` | 离线 + 实时(31) + 城市级覆盖审计(37) | 同上 |
| `scripts/ci/smoke_high_trust_local.py` | **本地部署后高保功能自测**（只读 HTTP；test 默认无需 token，online 传 `--token`）：A 部署健康 / B IP→经纬度→详细地址+邮编 / C 国家·城市·区划→邮编（含 L5 继承 L4）/ D 反查回归；共 37 项，任何 FAIL 非 0 退出 | 服务已在 `--base`（默认 `http://127.0.0.1:8088`）运行；外部 IP 供应商需网络 |
| `GEO_VN_CSV=/path/xa.csv ... --live` | 追加 VN L3 与官方 `xa.csv` 交叉核对 | `xa.csv` |

工作流：
- `.github/workflows/ci.yml`：PR/Push 跑 Java 单测、前端 `npm ci && npm run check`、离线门禁。
- `.github/workflows/geo-data-audit.yml`：`workflow_dispatch` / 每周定时，在带 `geo-data` 标签的 self-hosted runner
  上以只读账号巡检真实库（仓库不含真实数据，GitHub 托管 runner 无法访问本地库）；需配置 secrets
  `MYSQL_HOST/MYSQL_PORT/MYSQL_DB/MYSQL_USER/MYSQL_PASSWORD`（可选 `GEO_VN_CSV`）。
- `.github/workflows/geo-data-audit.yml` 执行 `--all`：31 项完整性巡检（**gate 默认 18 检查 / 带 `--vn-csv` 为 19 检查**，含 `cn.admin` 与 `postal.cn`）+ 37 城市级覆盖审计（含中国大陆后节点 707,830 / 有效 670,021 = 94.7%；详见 `docs/geo/中国大陆行政区划数据_L1-L5_20261225.md` 与 `城市级邮编覆盖与补全报告.md`）。
- 本地自测证据：`docs/geo/local_self_test_high_trust_20261225.txt`（2026-12-25 本地 test 部署 36 PASS / 0 FAIL / 1 INFO）。
- 离线检查含 CN 数据快照（`scripts/geo/data/cn_admin/`，约 2.0MB：官方 DMFW 41,908 行 + 坐标/拼音 + GeoNames CN 邮编 2,352 行）与脚本 `40~43`。

本地建议：导入/修复/绑定后执行 `PYTHON=/usr/bin/python3 scripts/ci/geo_data_gate.sh --live`，或直接跑
`31_geo_data_audit.py`；与 `30/32/34` 脚本的 `--apply` 配合作为变更后必过门禁。
