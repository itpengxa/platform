#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
区划/邮编数据质量巡检（GEO-004，只读，不写库）。

检查项（FAIL 会以非 0 退出，适合导入/修复后或定时巡检）：
  A. 层级结构：跨国父级、孤儿、path 与父路径一致性、父子 level 连续（混合层级规则单列提示）
  B. VN：L3 父级与 source_id 省码一致性；L3/L4/L5 行数；可选 --vn-csv 官方数据交叉核对；
     CN：启用/max_level=5、L1-L5 节点数（31/333/2845/38699 + CN）、新旧区划核对、孤儿/路径/编码
  C. ID 序列：geo_region_id_seq level=0 全局序列存在且 next_id > 全表（geo_region + geo_region_l5）MAX(id)
  D. 邮编：源/国家/空值；VN 官方源覆盖/悬空；JP 官方源（KEN_ALL）绑定/悬空；GeoNames 绑定/悬空；
     来源注册表（geo_postal_source）；启用国家覆盖/缺口计数（城市级覆盖明细见 37_audit_city_postal.py）
  C2. 法国层级：FR L3 省→L2 大区 101/101 正确、path 一致、Paris 归 Île-de-France（FAIL）
  E. 历史快照：剩余 geo_region_<cc> 快照表数量/大小（仅 WARN，不 FAIL；归档后可忽略）

用法：
  python3 31_geo_data_audit.py
  python3 31_geo_data_audit.py --vn-csv /tmp/postal/xa.csv
  python3 31_geo_data_audit.py --json
环境变量：MYSQL_HOST/PORT/USER/PASSWORD/DB（默认 platform/platform@127.0.0.1/platform）。
"""
import argparse
import csv
import json
import os
import re
import sys
import time
import unicodedata

import pymysql

EXCLUDE_SNAPSHOT = {"geo_region_l5", "geo_region_point", "geo_region_report", "geo_region_id_seq"}


def connect():
    return pymysql.connect(
        host=os.environ.get("MYSQL_HOST", "127.0.0.1"),
        port=int(os.environ.get("MYSQL_PORT", "3306")),
        user=os.environ.get("MYSQL_USER", "platform"),
        password=os.environ.get("MYSQL_PASSWORD", "platform"),
        database=os.environ.get("MYSQL_DB", "platform"),
        charset="utf8mb4",
    )


def norm_name(name):
    special = str.maketrans({"đ": "d", "ð": "d", "ø": "o", "ł": "l", "ß": "ss",
                             "æ": "ae", "œ": "oe", "þ": "th"})
    prefixes = ("thanh pho ", "tinh ", "phuong ", "xa ", "quan ",
                "huyen ", "thi tran ", "dac khu ", "tp ")
    if not name:
        return ""
    s = unicodedata.normalize("NFKC", str(name)).strip().lower().translate(special)
    s = unicodedata.normalize("NFD", s)
    s = "".join(ch for ch in s if unicodedata.category(ch) != "Mn")
    s = re.sub(r"[\W_]+", " ", s, flags=re.UNICODE).strip()
    for p in prefixes:
        if s.startswith(p) and len(s) - len(p) >= 2:
            s = s[len(p):].strip()
            break
    return s.replace(" ", "")


def official_vn_check(cur, xa_path):
    with open(xa_path, "r", encoding="utf-8-sig", newline="") as f:
        xa = list(csv.DictReader(f))
    cur.execute(
        "SELECT r.id, r.code, r.name, l2.code FROM geo_region r JOIN geo_region l2 ON l2.id=r.parent_id "
        "WHERE r.country_code='VN' AND r.level=3"
    )
    rows = cur.fetchall()
    by_code = {r[1]: r for r in rows}
    by_key = {}
    for r in rows:
        by_key.setdefault((r[3], norm_name(r[2])), r)
    ok = 0
    bad = []
    unmatched = []
    for x in xa:
        ma_xa = (x.get("ma_xa") or "").strip()
        ma_tinh = (x.get("ma_tinh") or "").strip()
        ten = (x.get("ten") or "").strip()
        row = by_code.get(ma_xa) or by_key.get((ma_tinh, norm_name(ten)))
        if not row:
            unmatched.append(ma_xa)
        elif row[3] == ma_tinh:
            ok += 1
        else:
            bad.append((ma_xa, ma_tinh, row[3]))
    return {"total": len(xa), "ok": ok, "bad": len(bad), "unmatched": len(unmatched), "bad_sample": bad[:5]}


def main():
    ap = argparse.ArgumentParser(description="区划/邮编数据质量巡检（只读）")
    ap.add_argument("--vn-csv", help="官方 xa.csv 路径（可选，用于 VN L3 省份归属交叉核对）")
    ap.add_argument("--json", action="store_true", help="输出 JSON")
    args = ap.parse_args()

    conn = connect()
    cur = conn.cursor()
    t0 = time.time()
    results = []

    def add(level, key, ok, msg, value=None):
        results.append({"level": level, "key": key, "ok": bool(ok), "message": msg, "value": value})

    try:
        # ---------- A. 层级结构（一次扫描） ----------
        cur.execute(
            "SELECT COUNT(*) total_l2p, "
            "COALESCE(SUM(p.id IS NULL),0) orphan, "
            "COALESCE(SUM(r.country_code <> p.country_code),0) cross_country, "
            "COALESCE(SUM(r.path <> CONCAT(p.path, r.id, '/')),0) bad_path, "
            "COALESCE(SUM(p.level + 1 <> r.level),0) mixed_level "
            "FROM geo_region r LEFT JOIN geo_region p ON p.id = r.parent_id WHERE r.level >= 2"
        )
        total_l2p, orphan, cross, bad_path, mixed_level = [int(x or 0) for x in cur.fetchone()]
        add("FAIL", "hierarchy.orphan", orphan == 0, f"孤儿节点(level>=2): {orphan}", orphan)
        add("FAIL", "hierarchy.cross_country", cross == 0, f"跨国父级: {cross}", cross)
        add("FAIL", "hierarchy.path", bad_path == 0, f"path 与父路径不一致: {bad_path}", bad_path)
        add("INFO", "hierarchy.mixed_level", True,
            f"父子 level 不连续（混合层级规则：L4直挂L2/L5直挂L3等）: {mixed_level}", mixed_level)

        # ---------- B. VN ----------
        cur.execute(
            "SELECT level, COUNT(*) FROM geo_region WHERE country_code='VN' GROUP BY level ORDER BY level"
        )
        vn_by_level = {int(lv): int(c) for lv, c in cur.fetchall()}
        cur.execute(
            "SELECT COUNT(*) total, "
            "COALESCE(SUM(p.code IS NULL),0) no_l2, "
            "COALESCE(SUM(LEFT(r.source_id,2) <> p.code),0) wrong_parent, "
            "COALESCE(SUM(r.source_id IS NULL OR r.source_id NOT LIKE '%/%'),0) bad_source_id "
            "FROM geo_region r LEFT JOIN geo_region p ON p.id=r.parent_id "
            "WHERE r.country_code='VN' AND r.level=3"
        )
        vn_total, vn_no_l2, vn_wrong, vn_bad_sid = [int(x or 0) for x in cur.fetchone()]
        add("FAIL", "vn.l3.parent_semantics", vn_wrong == 0 and vn_no_l2 == 0 and vn_bad_sid == 0,
            f"VN L3 共 {vn_total}：父级与 source_id 省码不一致={vn_wrong}、无 L2={vn_no_l2}、source_id 格式异常={vn_bad_sid}",
            {"total": vn_total, "wrong": vn_wrong, "no_l2": vn_no_l2})
        cur.execute(
            "SELECT COUNT(*) FROM (SELECT code FROM geo_region WHERE country_code='VN' AND level=3 "
            "GROUP BY code HAVING COUNT(*) > 1) t"
        )
        vn_dup = int(cur.fetchone()[0])
        add("FAIL", "vn.l3.duplicate_code", vn_dup == 0, f"VN L3 code 重复组数: {vn_dup}", vn_dup)
        cur.execute(
            "SELECT COUNT(*) FROM geo_region r WHERE r.country_code='VN' AND r.level=4 "
            "AND NOT EXISTS (SELECT 1 FROM geo_region p WHERE p.id=r.parent_id AND p.level=3)"
        )
        vn_l4_direct_l2 = int(cur.fetchone()[0])
        add("INFO", "vn.l4.direct_l2", True,
            f"VN L4 直挂 L2（无 L3 祖先，不继承邮编）: {vn_l4_direct_l2} 条；VN 各层={vn_by_level}", vn_by_level)
        if args.vn_csv:
            if os.path.exists(args.vn_csv):
                off = official_vn_check(cur, args.vn_csv)
                add("FAIL", "vn.official", off["bad"] == 0 and off["unmatched"] == 0,
                    f"VN L3 对官方 xa.csv：省份一致 {off['ok']}/{off['total']}，不一致 {off['bad']}，未匹配 {off['unmatched']}",
                    off)
            else:
                add("WARN", "vn.official", True, f"--vn-csv 不存在：{args.vn_csv}")

        # ---------- C. ID 序列 ----------
        cur.execute("SELECT COALESCE(MAX(id),0) FROM geo_region")
        max_geo = int(cur.fetchone()[0])
        cur.execute("SELECT COALESCE(MAX(id),0) FROM geo_region_l5")
        max_l5 = int(cur.fetchone()[0])
        global_max = max(max_geo, max_l5)
        cur.execute("SELECT level, next_id FROM geo_region_id_seq ORDER BY level")
        seq = {int(lv): int(nid) for lv, nid in cur.fetchall()}
        if 0 in seq:
            seq_ok = seq[0] > global_max
            add("FAIL", "idseq.global", seq_ok,
                f"全局序列 level=0 next_id={seq[0]:,} vs 全表最大 ID={global_max:,}（geo_region={max_geo:,}, l5={max_l5:,}）",
                {"global_next": seq[0], "global_max": global_max, "legacy_rows": {k: v for k, v in seq.items() if k != 0}})
        else:
            add("FAIL", "idseq.global", False,
                "缺少 level=0 全局序列行（请执行 sql/geo_region_id_seq_global_008.sql）；旧 level=2~5={"
                f"{seq}}}", seq)

        # ---------- C2. 中国大陆（CN，官方国家地名信息库 L1-L5 + 社区邮编） ----------
        cur.execute("SELECT status, max_level FROM geo_country WHERE iso2='CN'")
        cn_row = cur.fetchone()
        cur.execute("SELECT level, COUNT(*) FROM geo_region WHERE country_code='CN' GROUP BY level ORDER BY level")
        cn_lv = {int(k): int(v) for k, v in cur.fetchall()}
        cur.execute("SELECT COUNT(*) FROM geo_region WHERE country_code='CN'")
        cn_total = int(cur.fetchone()[0])
        cur.execute("SELECT COUNT(*) FROM geo_region WHERE country_code='CN' AND parent_id<>0 AND NOT EXISTS "
                    "(SELECT 1 FROM geo_region p WHERE p.id=geo_region.parent_id AND p.country_code='CN')")
        cn_orphan = int(cur.fetchone()[0])
        cur.execute("SELECT COUNT(*) FROM geo_region c JOIN geo_region p ON p.id=c.parent_id "
                    "WHERE c.country_code='CN' AND c.path <> CONCAT(p.path, c.id, '/')")
        cn_bad_path = int(cur.fetchone()[0])
        cur.execute("SELECT COUNT(*) FROM geo_region WHERE country_code='CN' AND id=45 AND level=1")
        cn_root = int(cur.fetchone()[0])
        cur.execute("SELECT COUNT(*) FROM geo_region WHERE country_code='CN' AND source='CN_DMFW_2026' "
                    "AND source_id IN ('653228000000','653229000000','500157000000')")
        cn_new = int(cur.fetchone()[0])
        cn_ok = (cn_row is not None and int(cn_row[0]) == 1 and int(cn_row[1]) == 5
                 and cn_total == 41909 and cn_lv == {1: 1, 2: 31, 3: 333, 4: 2845, 5: 38699}
                 and cn_orphan == 0 and cn_bad_path == 0 and cn_root == 1 and cn_new == 3)
        add("FAIL", "cn.admin", cn_ok,
            f"中国大陆 L1-L5：启用={cn_row[0] if cn_row else '-'}、max_level={cn_row[1] if cn_row else '-'}、"
            f"节点 {cn_total:,}（{cn_lv}）、孤儿={cn_orphan}、path 异常={cn_bad_path}、"
            f"新设/变更(和康/和安/两江)={cn_new}/3",
            {"levels": cn_lv, "total": cn_total, "orphan": cn_orphan, "bad_path": cn_bad_path,
             "status": cn_row[0] if cn_row else None, "max_level": cn_row[1] if cn_row else None})

        # ---------- C2. 法国层级修复核对（欧洲重点测试发现并修复：L3 省→L2 大区） ----------
        cur.execute("SELECT COUNT(*) FROM geo_region WHERE country_code='FR' AND level=3 AND status=1")
        fr_l3 = int(cur.fetchone()[0] or 0)
        cur.execute("SELECT COUNT(*) FROM geo_region r JOIN geo_region p ON p.id=r.parent_id "
                    "WHERE r.country_code='FR' AND r.level=3 AND r.status=1 AND p.country_code='FR' AND p.level=2")
        fr_l3_ok = int(cur.fetchone()[0] or 0)
        cur.execute("SELECT COUNT(*) FROM geo_region r JOIN geo_region p ON p.id=r.parent_id "
                    "WHERE r.country_code='FR' AND r.level=3 AND r.status=1 AND r.path <> CONCAT(p.path, r.id, '/')")
        fr_l3_bad_path = int(cur.fetchone()[0] or 0)
        cur.execute("SELECT COUNT(*) FROM geo_region r JOIN geo_region p ON p.id=r.parent_id "
                    "WHERE r.country_code='FR' AND r.level=4 AND r.status=1 "
                    "AND (p.level <> 3 OR r.path <> CONCAT(p.path, r.id, '/'))")
        fr_l4_bad = int(cur.fetchone()[0] or 0)
        cur.execute("SELECT path FROM geo_region WHERE country_code='FR' AND level=3 AND name='Paris' AND status=1")
        fr_paris_row = cur.fetchone()
        fr_paris = fr_paris_row[0] if fr_paris_row else None
        fr_ok = (fr_l3 == 101 and fr_l3_ok == 101 and fr_l3_bad_path == 0 and fr_l4_bad == 0
                 and fr_paris is not None and fr_paris.endswith("/20006348/30165578/"))
        add("FAIL", "geo.fr", fr_ok,
            f"法国层级：L3 省={fr_l3}，正确挂 L2={fr_l3_ok}，L3 path 异常={fr_l3_bad_path}，L4 异常={fr_l4_bad}，"
            f"Paris path={fr_paris}（应 .../20006348/30165578/）",
            {"l3": fr_l3, "l3_ok": fr_l3_ok, "l3_bad_path": fr_l3_bad_path, "l4_bad": fr_l4_bad, "paris_path": fr_paris})

        # ---------- D. 邮编 ----------
        cur.execute(
            "SELECT source, COUNT(*), COUNT(DISTINCT country_code), SUM(postal_code=''), SUM(city_name_norm='') "
            "FROM geo_postal_code GROUP BY source ORDER BY source"
        )
        postal_src = {}
        empty_postal = empty_norm = 0
        for src, c, cc, ep, en in cur.fetchall():
            postal_src[src] = {"rows": int(c), "countries": int(cc)}
            empty_postal += int(ep or 0)
            empty_norm += int(en or 0)
        cur.execute("SELECT COUNT(*), COUNT(DISTINCT country_code) FROM geo_postal_code")
        p_total, p_countries = [int(x or 0) for x in cur.fetchone()]
        add("FAIL", "postal.empty", empty_postal == 0 and empty_norm == 0,
            f"邮编表 {p_total:,} 行/{p_countries} 国；空 postal={empty_postal}、空归一化城市={empty_norm}",
            postal_src)
        cur.execute(
            "SELECT COUNT(*), SUM(EXISTS(SELECT 1 FROM geo_postal_code p WHERE p.region_id=r.id AND p.source='VN_DIACHI_2026')) "
            "FROM geo_region r WHERE r.country_code='VN' AND r.level=3"
        )
        vn_l3_ps, vn_l3_cov = [int(x or 0) for x in cur.fetchone()]
        add("FAIL", "postal.vn.l3", vn_l3_cov == vn_l3_ps,
            f"VN L3 邮编覆盖 {vn_l3_cov}/{vn_l3_ps}", {"covered": vn_l3_cov, "total": vn_l3_ps})
        cur.execute(
            "SELECT COUNT(*) FROM geo_postal_code p WHERE p.source='VN_DIACHI_2026' "
            "AND p.region_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM geo_region r WHERE r.id=p.region_id AND r.level=3)"
        )
        bad_region_ref = int(cur.fetchone()[0])
        cur.execute(
            "SELECT COUNT(*) FROM geo_postal_code p WHERE p.source='VN_DIACHI_2026' "
            "AND p.province_region_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM geo_region r WHERE r.id=p.province_region_id AND r.level=2)"
        )
        bad_prov_ref = int(cur.fetchone()[0])
        add("FAIL", "postal.vn.refs", bad_region_ref == 0 and bad_prov_ref == 0,
            f"VN 邮编 region_id 悬空={bad_region_ref}、province_region_id 悬空={bad_prov_ref}",
            {"bad_region": bad_region_ref, "bad_province": bad_prov_ref})
        # 非 VN 邮编节点绑定（GEO-004）：悬空引用为 0；覆盖率作为 WARN/INFO 观测
        cur.execute(
            "SELECT COUNT(*), COALESCE(SUM(province_region_id IS NOT NULL),0), COALESCE(SUM(region_id IS NOT NULL),0) "
            "FROM geo_postal_code WHERE source='GEONAMES'"
        )
        gn_total, gn_prov, gn_reg = [int(x or 0) for x in cur.fetchone()]
        cur.execute(
            "SELECT COUNT(*) FROM geo_postal_code p WHERE p.source='GEONAMES' AND ("
            " (p.province_region_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM geo_region r WHERE r.id=p.province_region_id AND r.country_code=p.country_code AND r.level=2))"
            " OR (p.region_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM geo_region r WHERE r.id=p.region_id AND r.country_code=p.country_code AND r.level IN (3,4))))"
        )
        gn_bad_refs = int(cur.fetchone()[0])
        add("FAIL", "postal.bind.refs", gn_bad_refs == 0,
            f"非 VN(GeoNames) 节点绑定悬空引用={gn_bad_refs}；已绑定 province={gn_prov}/{gn_total} ({gn_prov / max(gn_total, 1):.1%})、region={gn_reg}/{gn_total} ({gn_reg / max(gn_total, 1):.1%})",
            {"rows": gn_total, "province_bound": gn_prov, "region_bound": gn_reg, "bad_refs": gn_bad_refs})
        # 日本官方 KEN_ALL（GEO-004 高保）：必须全部绑定且悬空=0
        cur.execute(
            "SELECT COUNT(*), COALESCE(SUM(region_id IS NOT NULL),0), COALESCE(SUM(province_region_id IS NOT NULL),0) "
            "FROM geo_postal_code WHERE source='JP_JAPANPOST_2026'"
        )
        jp_total, jp_reg, jp_prov = [int(x or 0) for x in cur.fetchone()]
        cur.execute(
            "SELECT COUNT(*) FROM geo_postal_code p WHERE p.source='JP_JAPANPOST_2026' AND ("
            " (p.region_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM geo_region r WHERE r.id=p.region_id AND r.country_code='JP' AND r.level IN (3,4)))"
            " OR (p.province_region_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM geo_region r WHERE r.id=p.province_region_id AND r.country_code='JP' AND r.level=2)))"
        )
        jp_bad = int(cur.fetchone()[0])
        add("FAIL", "postal.jp.official", jp_total > 0 and jp_bad == 0 and jp_reg == jp_total and jp_prov == jp_total,
            f"JP 官方 KEN_ALL：{jp_total:,} 行，region 绑定={jp_reg:,}、province 绑定={jp_prov:,}、悬空={jp_bad}",
            {"rows": jp_total, "region_bound": jp_reg, "province_bound": jp_prov, "bad_refs": jp_bad})
        # 数据源注册表：VN/JP 官方源 official=1 + GeoNames 社区源
        cur.execute("SELECT code, official, enabled FROM geo_postal_source")
        src_rows = {r[0]: (int(r[1]), int(r[2])) for r in cur.fetchall()}
        reg_ok = (src_rows.get("VN_DIACHI_2026", (0, 0))[0] == 1
                  and src_rows.get("JP_JAPANPOST_2026", (0, 0))[0] == 1
                  and "GEONAMES" in src_rows)
        add("FAIL", "postal.source.registry", reg_ok,
            f"邮编来源注册表：{len(src_rows)} 个源；VN/JP 官方 official=1 + GEONAMES 已登记={reg_ok}",
            {k: {"official": v[0], "enabled": v[1]} for k, v in sorted(src_rows.items())})
        cur.execute(
            "SELECT COUNT(*) active, "
            "COALESCE(SUM(EXISTS(SELECT 1 FROM geo_postal_code p WHERE p.country_code=c.iso2)),0) with_postal "
            "FROM geo_country c WHERE c.status=1"
        )
        active, with_postal = [int(x or 0) for x in cur.fetchone()]
        add("WARN", "postal.global", True,
            f"启用国家邮编覆盖：{with_postal}/{active} 有数据，{active - with_postal} 无数据（GeoNames 兜底，不等同于每城覆盖）",
            {"active": active, "with_postal": with_postal, "without_postal": active - with_postal})
        cur.execute(
            "SELECT COUNT(*), COALESCE(SUM(region_id IS NOT NULL),0), COALESCE(SUM(province_region_id IS NOT NULL),0), "
            "COUNT(DISTINCT postal_code) FROM geo_postal_code WHERE country_code='CN'"
        )
        cn_p_rows, cn_p_reg, cn_p_prov, cn_p_codes = [int(x or 0) for x in cur.fetchone()]
        add("INFO", "postal.cn", True,
            f"中国大陆邮编（GeoNames 社区源）：{cn_p_rows:,} 行/{cn_p_codes:,} 码；绑定区县/地市={cn_p_reg:,}、"
            f"绑定省级={cn_p_prov:,}（未匹配仅保省级）；非官方数据，详见中国报告",
            {"rows": cn_p_rows, "postcodes": cn_p_codes, "region_bound": cn_p_reg, "province_bound": cn_p_prov})

        # IN/ID admin2 回填观测（V13；城市/县邮编检索排序，见 44_backfill_postal_admin2.py）
        cur.execute("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() "
                    "AND table_name='geo_postal_code' AND column_name='admin2_norm'")
        has_admin2 = int(cur.fetchone()[0] or 0) == 1
        adm = {}
        if has_admin2:
            cur.execute("SELECT country_code, COUNT(*), SUM(admin2_norm IS NOT NULL) FROM geo_postal_code "
                        "WHERE country_code IN ('IN','ID') GROUP BY country_code")
            for cc, total, filled in cur.fetchall():
                adm[cc] = {"total": int(total), "filled": int(filled or 0)}
        add("INFO", "postal.admin2", True,
            f"IN/ID admin2 回填（V13）：IN={adm.get('IN', {}).get('filled', 0):,}/{adm.get('IN', {}).get('total', 0):,}，"
            f"ID={adm.get('ID', {}).get('filled', 0):,}/{adm.get('ID', {}).get('total', 0):,}；"
            "IN/ID 城市/县查询按 admin2 优先（Kota Bandung/Kota Denpasar/Mumbai 等）",
            {"columns": has_admin2, "countries": adm})

        # ---------- E. 历史快照 ----------
        cur.execute(
            "SELECT COUNT(*), ROUND(COALESCE(SUM(data_length+index_length),0)/1024/1024/1024,2) "
            "FROM information_schema.tables WHERE table_schema=DATABASE() "
            "AND table_name LIKE 'geo\\_region\\_%%' "
            "AND table_name NOT IN ('geo_region_l5','geo_region_point','geo_region_report','geo_region_id_seq') "
            "AND table_name NOT LIKE '%\\_bak\\_%'"
        )
        snap_cnt, snap_gb = cur.fetchone()
        snap_cnt, snap_gb = int(snap_cnt), float(snap_gb or 0)
        if snap_cnt == 0:
            add("INFO", "legacy.snapshots", True, "历史 geo_region_<cc> 快照表：已归档清理（0 张）", 0)
        else:
            add("WARN", "legacy.snapshots", True,
                f"历史 geo_region_<cc> 快照表仍在库：{snap_cnt} 张 / ~{snap_gb:.2f} GB（建议按 33_archive_legacy_snapshots.py 归档后清理）",
                {"tables": snap_cnt, "gb": snap_gb})

        # ---------- 汇总 ----------
        fails = [r for r in results if r["level"] == "FAIL" and not r["ok"]]
        warns = [r for r in results if r["level"] == "WARN"]
        summary = {
            "time": time.strftime("%Y-%m-%d %H:%M:%S"),
            "elapsed_s": round(time.time() - t0, 1),
            "pass": len(fails) == 0,
            "fail_count": len(fails),
            "warn_count": len(warns),
            "checks": results,
        }
        if args.json:
            print(json.dumps(summary, ensure_ascii=False, indent=2))
        else:
            for r in results:
                if not r["ok"]:
                    mark = "FAIL"
                elif r["level"] == "WARN":
                    mark = "WARN"
                elif r["level"] == "INFO":
                    mark = "INFO"
                else:
                    mark = "PASS"
                print(f"[{mark}] {r['key']}: {r['message']}")
            print(f"\n{'PASS' if summary['pass'] else 'FAIL'} checks={len(results)} fail={len(fails)} warn={len(warns)} "
                  f"elapsed={summary['elapsed_s']}s")
        return 0 if summary["pass"] else 1
    finally:
        conn.close()


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        sys.exit(130)
