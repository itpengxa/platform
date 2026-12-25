#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
邮编缺口分析与补全路线（只读；2026-12-25，第 6 轮数据支持）。

回答两个问题：
  1) 为什么「启用国家无邮编数据」看起来很多？—— 口径与数据源覆盖；
  2) 哪些能补、哪些不能补、先补哪些？

数据源：
  - MySQL platform：geo_country / geo_region / geo_postal_code（只读）；
  - 可选 --audit-json：37_audit_city_postal.py --json 的结果（提供节点级 effective/missing）；
  - GeoNames countryInfo.txt（Postal Code Format / Postal Code Regex 列，CC BY 4.0）：
    用于区分「有邮编体系但未接入数据」与「GeoNames 未记录邮编格式（多为无邮编体系/仅 PO Box）」。

用法：
  /usr/bin/python3 scripts/geo/46_postal_gap_analysis.py \
      --audit-json /tmp/city_final.json \
      --out-csv docs/geo/postal_gap_analysis_20261225.csv
"""
import argparse
import csv
import json
import os
import sys

import pymysql

DEFAULT_COUNTRY_INFO = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                    "data", "geonames_countryInfo_20261225.txt")


def connect():
    return pymysql.connect(
        host=os.environ.get("MYSQL_HOST", "127.0.0.1"), port=int(os.environ.get("MYSQL_PORT", "3306")),
        user=os.environ.get("MYSQL_USER", "platform"), password=os.environ.get("MYSQL_PASSWORD", "platform"),
        database=os.environ.get("MYSQL_DB", "platform"), charset="utf8mb4", autocommit=True,
    )


def load_country_info(path):
    """GeoNames countryInfo：iso2 -> {name, fmt, regex}。"""
    info = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            if line.startswith("#") or not line.strip():
                continue
            p = line.rstrip("\n").split("\t")
            if len(p) >= 15:
                info[p[0]] = {"name": p[4], "fmt": p[13].strip(), "regex": p[14].strip()}
    return info


def main():
    ap = argparse.ArgumentParser(description="邮编缺口分析（只读）")
    ap.add_argument("--audit-json", help="37_audit_city_postal.py --json 输出（可选）")
    ap.add_argument("--country-info", default=DEFAULT_COUNTRY_INFO,
                    help=f"GeoNames countryInfo.txt（默认 {DEFAULT_COUNTRY_INFO}）")
    ap.add_argument("--out-csv", default=None, help="输出 CSV 路径（可选）")
    args = ap.parse_args()

    info = load_country_info(args.country_info)
    audit = {}
    if args.audit_json and os.path.exists(args.audit_json):
        audit = json.load(open(args.audit_json, encoding="utf-8")).get("countries", {})

    conn = connect()
    cur = conn.cursor()
    cur.execute("SELECT iso2, COALESCE(name_ch, name), COALESCE(name_en, name), status, max_level FROM geo_country")
    countries = {r[0]: {"iso2": r[0], "name_ch": r[1], "name_en": r[2], "status": int(r[3]), "max_level": r[4]}
                 for r in cur.fetchall()}
    cur.execute("SELECT country_code, COUNT(*), COUNT(DISTINCT postal_code), "
                "SUM(region_id IS NOT NULL), SUM(province_region_id IS NOT NULL) "
                "FROM geo_postal_code WHERE status=1 GROUP BY country_code")
    postal = {r[0]: {"rows": int(r[1]), "codes": int(r[2]), "region_rows": int(r[3] or 0),
                     "province_rows": int(r[4] or 0)} for r in cur.fetchall()}
    # 节点范围与 37 审计一致：status=1、L2~L4、排除 STREET（审计还含 SG/PN 两个未启用国家的节点）
    cur.execute("SELECT country_code, COUNT(*) FROM geo_region WHERE status=1 AND level BETWEEN 2 AND 4 "
                "AND (region_type IS NULL OR region_type <> 'STREET') GROUP BY country_code")
    node_counts = {r[0]: int(r[1]) for r in cur.fetchall()}
    cur.execute("SELECT COUNT(*) FROM geo_postal_source")
    source_count = int(cur.fetchone()[0])
    conn.close()

    enabled = [c for c in countries.values() if c["status"] == 1]
    enabled_cc = {c["iso2"] for c in enabled}
    with_postal = {cc for cc in enabled_cc if postal.get(cc, {}).get("rows", 0) > 0}
    no_postal = sorted(enabled_cc - with_postal)

    fmt_list, nofmt_list = [], []
    for cc in no_postal:
        ci = info.get(cc, {})
        has_fmt = bool(ci.get("fmt") or ci.get("regex"))
        (fmt_list if has_fmt else nofmt_list).append(cc)

    audit_cc = set(audit.keys())
    audit_no_rows = sorted(audit_cc - set(postal.keys()))
    extra_no_rows = sorted(set(audit_no_rows) - set(no_postal))

    # 组装每个国家的明细
    rows_out = []
    for cc in sorted(set(enabled_cc) | audit_cc):
        c = countries.get(cc, {"iso2": cc, "name_ch": cc, "name_en": cc, "status": 0, "max_level": None})
        p = postal.get(cc, {"rows": 0, "codes": 0, "region_rows": 0, "province_rows": 0})
        a = audit.get(cc, {})
        nodes = int(a.get("total", node_counts.get(cc, 0)) or 0)
        effective = int(a.get("effective", 0) or 0) if a else 0
        missing = int(a.get("missing", 0) or 0) if a else (nodes if p["rows"] == 0 else 0)
        ci = info.get(cc, {})
        has_fmt = bool(ci.get("fmt") or ci.get("regex"))
        if p["rows"] == 0:
            bucket = "NO_POSTAL_WITH_FORMAT" if has_fmt else "NO_POSTAL_NO_FORMAT"
            note = "有邮编体系但无数据源（待接入官方/OSM/OpenAddresses）" if has_fmt else "GeoNames 无邮编格式（多为无邮编体系/仅 PO Box，需逐国核验，不编造）"
        elif missing > 0:
            if p["region_rows"] == 0 and p["province_rows"] == 0:
                bucket = "HAS_DATA_UNBOUND"
                note = "已有邮编行但完全未绑定节点（本地名/英文名/坐标不匹配，优先修复绑定）"
            elif p["region_rows"] == 0:
                bucket = "HAS_DATA_PROVINCE_ONLY"
                note = "仅省级绑定，基层节点大量未覆盖（补绑定/坐标/名称）"
            else:
                bucket = "HAS_DATA_PARTIAL"
                note = "部分节点缺失（源粒度/名称/坐标/边界缺口，可补绑定或补源）"
        else:
            bucket = "HAS_DATA_OK"
            note = ""
        cov = round(effective / nodes * 100, 1) if a and nodes else None
        rows_out.append({
            "bucket": bucket, "iso2": cc, "name_ch": c["name_ch"], "name_en": c["name_en"],
            "enabled": 1 if c["status"] == 1 else 0, "max_level": c.get("max_level"),
            "postal_format": ci.get("fmt", ""), "postal_regex": ci.get("regex", ""),
            "postal_rows": p["rows"], "postal_codes": p["codes"],
            "region_bound_rows": p["region_rows"], "province_bound_rows": p["province_rows"],
            "nodes_l2_l4": nodes, "audit_effective": effective if a else "", "audit_missing": missing if a else "",
            "coverage_pct": cov if cov is not None else "", "note": note,
        })

    def brief(cc_list, limit=30):
        items = []
        for cc in cc_list:
            c = countries.get(cc, {"name_ch": cc})
            n = int(audit.get(cc, {}).get("total", node_counts.get(cc, 0)) or 0)
            items.append((n, cc, c["name_ch"]))
        return "、".join(f"{cc}({name},{n})" for n, cc, name in sorted(items, reverse=True)[:limit])

    print("=" * 96)
    print("邮编缺口分析（只读）  " + ("含 37 审计 JSON" if audit else "未提供 --audit-json，节点缺失按粗略值"))
    print("=" * 96)
    print(f"启用国家：{len(enabled)}；有邮编数据：{len(with_postal)}；无任何邮编数据：{len(no_postal)}")
    print(f"  - 有邮编体系但无数据（GeoNames 记录 Postal Code Format/Regex）：{len(fmt_list)} 国")
    print(f"    {brief(fmt_list)}")
    print(f"  - GeoNames 无邮编格式（无邮编体系/仅 PO Box 候选，需逐国核验）：{len(nofmt_list)} 国")
    print(f"    {', '.join(nofmt_list)}")
    if audit:
        print(f"37 审计国家数：{len(audit_cc)}（含未启用 {len(audit_cc - enabled_cc)} 国：{','.join(sorted(audit_cc - enabled_cc)) or '-'}）；"
              f"审计中无邮编行国家 {len(audit_no_rows)} = 启用无数据 {len(no_postal)} + 未启用 {','.join(extra_no_rows) or '-'}")
        print(f"  （旧报告写的「118 个启用国家无邮编」即该审计口径；实际启用国家为 {len(no_postal)} 个，另 2 个为未启用 SG/PN）")
    partial = [r for r in rows_out if r["postal_rows"] > 0 and isinstance(r["audit_missing"], int) and r["audit_missing"] > 0]
    partial.sort(key=lambda r: -r["audit_missing"])
    print(f"\n有数据但仍有节点缺失的国家：{len(partial)} 国，合计缺失 {sum(r['audit_missing'] for r in partial):,} 节点")
    for r in partial[:20]:
        print(f"  {r['iso2']}: missing={r['audit_missing']:,}/{r['nodes_l2_l4']:,} ({r['coverage_pct']}%) "
              f"rows={r['postal_rows']:,} region_bound_rows={r['region_bound_rows']:,} province_bound_rows={r['province_bound_rows']:,} [{r['bucket']}]")
    unbound = [r for r in rows_out if r["bucket"] in ("HAS_DATA_UNBOUND", "HAS_DATA_PROVINCE_ONLY")]
    print(f"\n绑定问题突出（有行但基层绑定弱）：{len(unbound)} 国")
    for r in sorted(unbound, key=lambda r: -(r["postal_rows"] or 0))[:15]:
        print(f"  {r['iso2']}: rows={r['postal_rows']:,} codes={r['postal_codes']:,} nodes={r['nodes_l2_l4']:,} "
              f"region_bound_rows={r['region_bound_rows']:,} province_bound_rows={r['province_bound_rows']:,} [{r['bucket']}]")
    print(f"\n来源注册 geo_postal_source={source_count} 条")

    if args.out_csv:
        os.makedirs(os.path.dirname(os.path.abspath(args.out_csv)), exist_ok=True)
        with open(args.out_csv, "w", encoding="utf-8-sig", newline="") as f:
            w = csv.DictWriter(f, fieldnames=list(rows_out[0].keys()))
            w.writeheader()
            w.writerows(rows_out)
        print(f"\nCSV 已写：{args.out_csv}（{len(rows_out)} 行）")
    print("=" * 96)


if __name__ == "__main__":
    sys.exit(main())
