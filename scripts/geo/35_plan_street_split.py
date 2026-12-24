#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
行政区划 / 街道拆表只读评估与迁移方案生成（GEO-004，P0-3 剩余；本脚本不写库、不迁移）。

目标：评估把 geo_region 中 `region_type='STREET'` 的行（L3/L4/L5 街道，约 940 万行）
拆到 `geo_region_street`，`geo_region` 仅保留行政区划/居民点（约 70.8 万行）；
`geo_region_l5`（约 3,594 万行）保持/并入街道存储，并评估依赖、磁盘、步骤与回滚。

用法：
  python3 35_plan_street_split.py                 # 人类可读报告
  python3 35_plan_street_split.py --json          # JSON（供 CI/报告引用）
环境变量同其它治理脚本（MYSQL_*）；只读账号即可。
"""
import argparse
import json
import os
import sys

import pymysql


def connect():
    return pymysql.connect(
        host=os.environ.get("MYSQL_HOST", "127.0.0.1"),
        port=int(os.environ.get("MYSQL_PORT", "3306")),
        user=os.environ.get("MYSQL_USER", "platform"),
        password=os.environ.get("MYSQL_PASSWORD", "platform"),
        database=os.environ.get("MYSQL_DB", "platform"),
        charset="utf8mb4",
    )


def scalar(cur, sql, args=None):
    cur.execute(sql, args) if args else cur.execute(sql)
    r = cur.fetchone()
    return r[0] if r else None


def main():
    ap = argparse.ArgumentParser(description="行政区划/街道拆表只读评估（不写库）")
    ap.add_argument("--json", action="store_true", help="输出 JSON")
    args = ap.parse_args()
    conn = connect()
    cur = conn.cursor()
    out = {"database": os.environ.get("MYSQL_DB", "platform"), "readonly": True}
    try:
        cur.execute(
            "SELECT COUNT(*) total, COALESCE(SUM(UPPER(region_type)='STREET'),0) street, "
            "COALESCE(SUM(UPPER(region_type)<>'STREET'),0) admin FROM geo_region"
        )
        total, street, admin = [int(x or 0) for x in cur.fetchone()]
        out["geo_region"] = {"total": total, "street": street, "non_street": admin,
                             "street_ratio": round(street / max(total, 1), 4)}
        by_level = []
        cur.execute(
            "SELECT level, COALESCE(SUM(UPPER(region_type)='STREET'),0) street, "
            "COALESCE(SUM(UPPER(region_type)<>'STREET'),0) admin, COUNT(*) total "
            "FROM geo_region GROUP BY level ORDER BY level"
        )
        for lv, st, ad, tt in cur.fetchall():
            by_level.append({"level": int(lv), "street": int(st), "non_street": int(ad), "total": int(tt)})
        out["by_level"] = by_level
        cur.execute(
            "SELECT COUNT(*) FROM geo_region r JOIN geo_region p ON p.id=r.parent_id "
            "WHERE UPPER(p.region_type)='STREET' AND UPPER(COALESCE(r.region_type,''))<>'STREET'"
        )
        out["non_street_with_street_parent"] = int(cur.fetchone()[0])
        cur.execute(
            "SELECT COUNT(*) FROM geo_region r JOIN geo_region p ON p.id=r.parent_id "
            "WHERE UPPER(r.region_type)='STREET' AND UPPER(COALESCE(p.region_type,''))<>'STREET'"
        )
        out["street_with_admin_parent"] = int(cur.fetchone()[0])
        out["geo_region_l5"] = {"rows": int(scalar(cur, "SELECT COUNT(*) FROM geo_region_l5"))}
        cur.execute("SELECT UPPER(COALESCE(region_type,'')), COUNT(*) FROM geo_region_l5 GROUP BY 1 ORDER BY 2 DESC")
        out["geo_region_l5"]["by_type"] = {str(k or ""): int(v) for k, v in cur.fetchall()}
        cur.execute(
            "SELECT table_name, ROUND((data_length+index_length)/1024/1024/1024,2) gb, table_rows "
            "FROM information_schema.tables WHERE table_schema=DATABASE() "
            "AND table_name IN ('geo_region','geo_region_l5','geo_region_point','geo_postal_code') "
            "ORDER BY (data_length+index_length) DESC"
        )
        out["table_sizes"] = [{"table": t, "gb": float(g or 0), "est_rows": int(r or 0)} for t, g, r in cur.fetchall()]
        # 引用 geo_region.id 的列（信息模式扫描；不含 snapshots/备份表）
        cur.execute(
            "SELECT table_name, column_name FROM information_schema.columns WHERE table_schema=DATABASE() "
            "AND column_name IN ('region_id','parent_id','province_region_id','root_id','id') "
            "AND table_name IN ('geo_postal_code','geo_region_report','geo_region_l5','geo_region_point',"
            "'platform_api_access_stat','geo_l5_audit','geo_region','geo_validation_log') "
            "ORDER BY table_name, column_name"
        )
        out["region_id_references"] = [f"{t}.{c}" for t, c in cur.fetchall()]
        # 父子 level 规则与路径抽样依赖
        cur.execute(
            "SELECT COUNT(*) FROM geo_region WHERE level>=2 AND NOT EXISTS "
            "(SELECT 1 FROM geo_region p WHERE p.id=geo_region.parent_id)"
        )
        out["orphans"] = int(cur.fetchone()[0])
        cur.execute(
            "SELECT COUNT(*) FROM geo_region r JOIN geo_region p ON p.id=r.parent_id "
            "WHERE r.level>=2 AND r.path <> CONCAT(p.path, r.id, '/')"
        )
        out["bad_path"] = int(cur.fetchone()[0])
        cur.execute(
            "SELECT COUNT(*) FROM geo_region WHERE UPPER(COALESCE(region_type,''))='STREET' "
            "AND level IN (3,4) AND latitude IS NOT NULL"
        )
        out["street_with_coord"] = int(cur.fetchone()[0])
        out["estimated_split"] = {
            "admin_rows": admin,
            "street_rows": street,
            "admin_share_of_rows": round(admin / max(total, 1), 4),
            "note": "geo_region_l5 35.9M 街道保持独立或并入 geo_region_street；迁移需单独窗口+备份+回滚",
        }
    finally:
        conn.close()

    if args.json:
        print(json.dumps(out, ensure_ascii=False, indent=2))
        return 0

    print(f"[geo_region] total={total:,} street={street:,} non_street={admin:,} "
          f"(street {out['geo_region']['street_ratio']:.1%})")
    for b in by_level:
        print(f"  L{b['level']}: total={b['total']:,} street={b['street']:,} non_street={b['non_street']:,}")
    print(f"[dependency] 非街道子节点挂在街道下={out['non_street_with_street_parent']}；"
          f"街道节点挂非街道父级={out['street_with_admin_parent']}（允许）")
    print(f"[geo_region_l5] rows={out['geo_region_l5']['rows']:,} by_type={out['geo_region_l5']['by_type']}")
    print(f"[integrity] orphans={out['orphans']} bad_path={out['bad_path']}")
    print("[table sizes]")
    for t in out["table_sizes"]:
        print(f"  {t['table']}: {t['gb']:.2f} GiB (est_rows={t['est_rows']:,})")
    print(f"[estimated split] admin_rows={admin:,} street_rows={street:,}；"
          "geo_region_l5 保持/合并需在迁移窗口决定")
    print("[plan] 1) 冻结写入/公告；2) 备份 geo_region → geo_region_bak_YYYYMMDD；"
          "3) CREATE geo_region_admin/geo_region_street 并按 region_type 回填；"
          "4) 校验行数/path/父子引用/坐标；5) 应用切读（admin 走 geo_region_admin，街道走 geo_region_street）；"
          "6) 回滚=恢复旧表名/保留 geo_region_bak；7) 稳定后归档 DROP 旧表。详见 docs/geo/街道拆表迁移方案.md")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        sys.exit(130)
