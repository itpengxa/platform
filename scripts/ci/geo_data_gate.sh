#!/usr/bin/env bash
# GEO 数据门禁（GEO-004）：离线语法/契约检查 + 可选实时数据巡检（31_geo_data_audit.py）。
#
# 用法：
#   scripts/ci/geo_data_gate.sh              # 离线：Python 治理脚本语法检查 + 必需文件/契约检查
#   scripts/ci/geo_data_gate.sh --live       # 实时：调用 31 巡检当前 MYSQL_* 指向的库（PASS=0，FAIL=非0）
#   scripts/ci/geo_data_gate.sh --city       # 实时：调用 37 输出城市级 L2/L3/L4 邮编覆盖审计（只读）
#   scripts/ci/geo_data_gate.sh --all        # 离线 + 实时(31) + 城市级覆盖审计(37)
#   GEO_VN_CSV=/path/xa.csv scripts/ci/geo_data_gate.sh --live   # 追加 VN 官方 xa.csv 交叉核对
#   PYTHON=/usr/bin/python3 scripts/ci/geo_data_gate.sh --live  # 指定带 pymysql 的解释器
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
PY="${PYTHON:-python3}"
MODE="${1:---offline}"

offline() {
  echo "[gate] offline checks: python compile + required files"
  "$PY" -m py_compile \
    "$ROOT/scripts/geo/30_import_postal_codes.py" \
    "$ROOT/scripts/geo/31_geo_data_audit.py" \
    "$ROOT/scripts/geo/32_repair_geo_hierarchy.py" \
    "$ROOT/scripts/geo/33_archive_legacy_snapshots.py" \
    "$ROOT/scripts/geo/34_bind_postal_regions.py" \
    "$ROOT/scripts/geo/35_plan_street_split.py" \
    "$ROOT/scripts/geo/36_import_official_postal.py" \
    "$ROOT/scripts/geo/37_audit_city_postal.py" \
    "$ROOT/scripts/geo/38_fill_city_postal.py" \
    "$ROOT/scripts/geo/39_import_jp_official_postal.py" \
    "$ROOT/scripts/geo/40_fetch_cn_dmfw.py" \
    "$ROOT/scripts/geo/41_extract_cn_coords.py" \
    "$ROOT/scripts/geo/42_import_cn_admin.py" \
    "$ROOT/scripts/geo/43_import_cn_postal.py" \
    "$ROOT/scripts/geo/44_backfill_postal_admin2.py" \
    "$ROOT/scripts/geo/45_repair_fr_hierarchy.py" \
    "$ROOT/scripts/geo/46_postal_gap_analysis.py" \
    "$ROOT/scripts/geo/geo_batch.py"
  local required=(
    "sql/geo_postal_code_007.sql"
    "sql/geo_region_id_seq_global_008.sql"
    "sql/geo_import_batch_009.sql"
    "platform-bootstrap/src/main/resources/db/migration/V9__geo_import_batch.sql"
    "platform-bootstrap/src/main/resources/db/migration/V11__geo_postal_jp_source.sql"
    "platform-bootstrap/src/main/resources/db/migration/V12__geo_cn_enable.sql"
    "platform-bootstrap/src/main/resources/db/migration/V13__geo_postal_admin2.sql"
    "sql/geo_postal_source_011.sql"
    "sql/geo_cn_enable_012.sql"
    "sql/geo_postal_admin2_013.sql"
    "scripts/geo/data/cn_admin/cn_dmfw_20261225.csv"
    "scripts/geo/data/cn_admin/cn_dmfw_20261225.manifest.json"
    "scripts/geo/data/cn_admin/cn_coords_2025.csv"
    "scripts/geo/data/cn_admin/cn_coords_2025.manifest.json"
    "scripts/geo/data/cn_admin/cn_pinyin_2025.csv"
    "scripts/geo/data/cn_admin/cn_pinyin_2025.manifest.json"
    "scripts/geo/data/cn_admin/geonames_cn_postal/CN.txt"
    "scripts/geo/data/cn_admin/geonames_cn_postal/readme.txt"
    "scripts/geo/data/cn_admin/SOURCE.md"
    "docs/geo/openapi.yaml"
    "docs/geo/城市级邮编覆盖与补全报告.md"
    "docs/geo/中国大陆行政区划数据_L1-L5_20261225.md"
    "docs/geo/项目结构评审与改进建议.md"
    "docs/geo/邮政编号接口与数据覆盖.md"
    "docs/geo/多国高保功能测试与修复报告_20261225.md"
    "docs/geo/multi_country_self_test_20261225.txt"
    "docs/geo/swagger_groups_20261225.txt"
    "docs/geo/eu_hierarchy_and_admin2_repair_20261225.txt"
    "docs/geo/data_audit_20261225_multi.txt"
    "docs/geo/city_postal_audit_20261225_multi.md"
    "docs/geo/Swagger接口文档完善说明_20261225.md"
    "docs/geo/swagger_docs_completeness_20261225.txt"
    "scripts/geo/data/geonames_countryInfo_20261225.txt"
    "docs/geo/邮编缺口分析与补全方案_20261225.md"
    "docs/geo/postal_gap_analysis_20261225.csv"
    "Dockerfile"
    ".dockerignore"
    ".gitlab-ci.yml"
    "docs/deploy/中台基座迁移与部署规划_20261225.md"
    "script/deploy/prod.env.example"
    "script/deploy/nginx-geo.conf.example"
    "script/deploy/backup-db.sh"
    "script/deploy/README.md"
    "script/bin/platform.sh"
    "script/docker/docker-compose.yml"
  )
  local f
  for f in "${required[@]}"; do
    [[ -f "$ROOT/$f" ]] || { echo "[gate] MISSING $f" >&2; exit 2; }
  done
  if command -v bash >/dev/null 2>&1; then
    bash -n "$ROOT/script/bin/platform.sh" "$ROOT/script/deploy/backup-db.sh"
  fi
  echo "[gate] offline OK"
}

live() {
  echo "[gate] live data audit: ${MYSQL_HOST:-127.0.0.1}:${MYSQL_PORT:-3306}/${MYSQL_DB:-platform}"
  if [[ -n "${GEO_VN_CSV:-}" ]]; then
    "$PY" "$ROOT/scripts/geo/31_geo_data_audit.py" --vn-csv "$GEO_VN_CSV"
  else
    "$PY" "$ROOT/scripts/geo/31_geo_data_audit.py"
  fi
}

city() {
  echo "[gate] city-level postal coverage audit (37_audit_city_postal.py)"
  "$PY" "$ROOT/scripts/geo/37_audit_city_postal.py"
}

case "$MODE" in
  --offline) offline ;;
  --live) live ;;
  --city) city ;;
  --all) offline; live; city ;;
  -h|--help) sed -n '2,12p' "$0"; exit 0 ;;
  *) echo "unknown mode: $MODE" >&2; exit 2 ;;
esac
