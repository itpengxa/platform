#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
城市级（L2/L3/L4）节点邮编覆盖审计（GEO-004 高保/补全；只读，不写库）。

口径（按当前 API `lookupPostalCodes(countryCode, regionId)` 生效语义）：
  - 范围：`geo_region` 中 `status=1`、`region_type <> 'STREET'` 的 L2/L3/L4 节点（城市级/区划节点；
    街道 STREET 不计入本审计，街道通常由 L3/L4 继承邮编）。
  - 有邮编（effective）按以下任一命中：
      1. 直绑：L2 有 `geo_postal_code.province_region_id = node.id`；L3/L4 有 `region_id = node.id`；
      2. 继承（L4）：其 L3 祖先有直绑（`listByRegion(l3)`，VN/JP 等 L3 直绑城市 → L4 继承）；
      3. 名称回退：按节点 name/name_en 归一化后，在邮编 city_name_norm/province_name_norm 前缀命中；
      4. 子树聚合（补全兜底）：L3 聚合 L4 子节点直绑；L4 继承 L3 子树（含兄弟 L4）；L2 聚合后代直绑/继承。
  - 缺失：上述均无（即当前/补全后 API 在该节点上拿不到任何邮编）。
  - 另按国家汇总，区分「国家无任何邮编数据（no_source）」与「有数据但该节点未覆盖（source_gap）」。

用法：
  python3 37_audit_city_postal.py                              # 文本报告
  python3 37_audit_city_postal.py --json                       # JSON
  python3 37_audit_city_postal.py --output docs/geo/xxx.md     # 写文件
"""
import argparse
import bisect
import json
import os
import re
import sys
import time
import unicodedata
from collections import Counter, defaultdict

import pymysql

SPECIAL = str.maketrans({"đ": "d", "ð": "d", "ø": "o", "ł": "l", "ß": "ss",
                         "æ": "ae", "œ": "oe", "þ": "th"})
PREFIXES = ("thanh pho ", "tinh ", "phuong ", "xa ", "quan ",
            "huyen ", "thi tran ", "dac khu ", "tp ")
TRAILING_CITY = re.compile(r"(?i)(^|\s)city\s*$")


def norm_name(name):
    if not name:
        return ""
    s = unicodedata.normalize("NFKC", str(name)).strip().lower().translate(SPECIAL)
    s = unicodedata.normalize("NFD", s)
    s = "".join(ch for ch in s if unicodedata.category(ch) != "Mn")
    s = re.sub(r"[\W_]+", " ", s, flags=re.UNICODE).strip()
    for p in PREFIXES:
        if s.startswith(p) and len(s) - len(p) >= 2:
            s = s[len(p):].strip()
            break
    return s.replace(" ", "")


def query_variants(raw):
    base = norm_name(raw)
    if not base:
        return []
    out = [base]
    if raw and TRAILING_CITY.search(str(raw).strip()):
        alt = norm_name(TRAILING_CITY.sub("", str(raw).strip()).strip())
        if alt and alt not in out:
            out.append(alt)
    return out


def connect():
    return pymysql.connect(
        host=os.environ.get("MYSQL_HOST", "127.0.0.1"),
        port=int(os.environ.get("MYSQL_PORT", "3306")),
        user=os.environ.get("MYSQL_USER", "platform"),
        password=os.environ.get("MYSQL_PASSWORD", "platform"),
        database=os.environ.get("MYSQL_DB", "platform"),
        charset="utf8mb4",
    )


def has_prefix(sorted_list, pref):
    if not pref or not sorted_list:
        return False
    i = bisect.bisect_left(sorted_list, pref)
    return i < len(sorted_list) and sorted_list[i].startswith(pref)


def main():
    ap = argparse.ArgumentParser(description="城市级（L2/L3/L4）邮编覆盖审计（只读）")
    ap.add_argument("--json", action="store_true")
    ap.add_argument("--output", help="写入文件路径（同时打印摘要）")
    ap.add_argument("--sources", default="GEONAMES,VN_DIACHI_2026,JP_JAPANPOST_2026",
                    help="纳入统计的 geo_postal_code.source（逗号分隔；基线审计可排除新源）")
    ap.add_argument("--binding-backup", default=None,
                    help="可选：用备份表（geo_postal_region_bak_*）还原 GEONAMES 绑定集，用于补全前/后对比")
    args = ap.parse_args()
    sources = [x.strip() for x in args.sources.split(",") if x.strip()]
    if not sources:
        raise SystemExit("sources 不能为空")
    src_in = ",".join(["%s"] * len(sources))
    binding_backup = None
    if args.binding_backup:
        if not re.fullmatch(r"[A-Za-z0-9_]+", args.binding_backup):
            raise SystemExit("binding-backup 表名非法")
        binding_backup = args.binding_backup
    t0 = time.time()
    conn = connect()
    cur = conn.cursor()
    try:
        cur.execute(
            "SELECT id, parent_id, country_code, level, region_type, name, name_en, name_ch, "
            "latitude, longitude, path FROM geo_region "
            "WHERE level BETWEEN 2 AND 4 AND UPPER(COALESCE(region_type,''))<>'STREET' AND status=1"
        )
        nodes = {}
        for r in cur.fetchall():
            nid = int(r[0])
            nodes[nid] = {
                "id": nid, "pid": int(r[1] or 0), "cc": r[2], "level": int(r[3]),
                "rt": (r[4] or "").upper(), "name": r[5] or "", "name_en": r[6] or "",
                "name_ch": r[7] or "", "lat": r[8] is not None, "path": r[10] or "",
            }
        # 全部 L1-L4 祖先链（用于找 L3/L2 祖先）
        cur.execute(
            "SELECT id, parent_id, level FROM geo_region "
            "WHERE level BETWEEN 1 AND 4 AND UPPER(COALESCE(region_type,''))<>'STREET' AND status=1"
        )
        anc = {int(r[0]): (int(r[1] or 0), int(r[2])) for r in cur.fetchall()}
        l2_cache = {}
        l3_cache = {}

        def ancestor_at(nid, target_level):
            cache = l2_cache if target_level == 2 else l3_cache
            if nid in cache:
                return cache[nid]
            cur_id = nid
            for _ in range(7):
                rec = anc.get(cur_id)
                if not rec:
                    break
                pid_, lv = rec
                if lv == target_level:
                    cache[nid] = cur_id
                    return cur_id
                cur_id = pid_
            cache[nid] = None
            return None

        cur.execute(
            f"SELECT DISTINCT country_code FROM geo_postal_code WHERE status=1 AND source IN ({src_in})",
            sources,
        )
        countries_with_postal = {r[0] for r in cur.fetchall()}
        cur.execute(
            f"SELECT DISTINCT region_id FROM geo_postal_code WHERE status=1 AND region_id IS NOT NULL "
            f"AND source IN ({src_in})",
            sources,
        )
        region_bound = {int(r[0]) for r in cur.fetchall()}
        cur.execute(
            f"SELECT DISTINCT province_region_id FROM geo_postal_code WHERE status=1 "
            f"AND province_region_id IS NOT NULL AND source IN ({src_in})",
            sources,
        )
        prov_bound = {int(r[0]) for r in cur.fetchall()}
        if binding_backup:
            if not binding_backup.startswith("geo_postal_region_bak_"):
                raise SystemExit("binding-backup 必须是 geo_postal_region_bak_* 表")
            cur.execute(
                f"SELECT DISTINCT region_id FROM `{binding_backup}` WHERE region_id IS NOT NULL"
            )
            backup_reg = {int(r[0]) for r in cur.fetchall()}
            cur.execute(
                f"SELECT DISTINCT province_region_id FROM `{binding_backup}` "
                "WHERE province_region_id IS NOT NULL"
            )
            backup_prov = {int(r[0]) for r in cur.fetchall()}
            if "GEONAMES" in sources:
                cur.execute(
                    "SELECT DISTINCT region_id FROM geo_postal_code WHERE status=1 AND source='GEONAMES' "
                    "AND region_id IS NOT NULL"
                )
                geoname_reg = {int(r[0]) for r in cur.fetchall()}
                cur.execute(
                    "SELECT DISTINCT province_region_id FROM geo_postal_code WHERE status=1 "
                    "AND source='GEONAMES' AND province_region_id IS NOT NULL"
                )
                geoname_prov = {int(r[0]) for r in cur.fetchall()}
                region_bound = (region_bound - geoname_reg) | backup_reg
                prov_bound = (prov_bound - geoname_prov) | backup_prov

        # 名称回退：按国家收集已归一化城市/省名（只统计纳入 source）
        city_norms = defaultdict(set)
        prov_norms = defaultdict(set)
        cur.execute(
            f"SELECT DISTINCT country_code, city_name_norm FROM geo_postal_code "
            f"WHERE status=1 AND city_name_norm <> '' AND source IN ({src_in})",
            sources,
        )
        for cc, n in cur.fetchall():
            city_norms[cc].add(n)
        cur.execute(
            f"SELECT DISTINCT country_code, province_name_norm FROM geo_postal_code "
            f"WHERE status=1 AND province_name_norm <> '' AND source IN ({src_in})",
            sources,
        )
        for cc, n in cur.fetchall():
            prov_norms[cc].add(n)
        city_list = {cc: sorted(v) for cc, v in city_norms.items()}
        prov_list = {cc: sorted(v) for cc, v in prov_norms.items()}

        # 子树聚合计数：region_bound 节点 → 其 L3/L2 祖先
        l3_sub = Counter()
        l2_sub = Counter()
        for rid in region_bound:
            n = nodes.get(rid)
            if n is None:
                continue
            if n["level"] == 3:
                l3_sub[rid] += 1
            elif n["level"] == 4:
                l3 = ancestor_at(rid, 3)
                if l3:
                    l3_sub[l3] += 1
            l2 = ancestor_at(rid, 2)
            if l2:
                l2_sub[l2] += 1

        def fallback(node):
            cc = node["cc"]
            if node["level"] == 2:
                for cand in (node["name"], node["name_en"]):
                    for q in query_variants(cand):
                        if has_prefix(prov_list.get(cc, []), q):
                            return True
                return False
            for cand in (node["name"], node["name_en"]):
                for q in query_variants(cand):
                    if has_prefix(city_list.get(cc, []), q) or has_prefix(prov_list.get(cc, []), q):
                        return True
            return False

        stats = defaultdict(Counter)
        cc_agg = defaultdict(Counter)
        cc_lv = defaultdict(Counter)
        miss_by_reason = defaultdict(Counter)
        missing_samples = defaultdict(list)
        type_stats = defaultdict(Counter)
        for n in nodes.values():
            lv = n["level"]
            cc = n["cc"]
            vn = "VN" if cc == "VN" else "other"
            st = stats[(lv, vn)]
            st["total"] += 1
            direct = (n["id"] in prov_bound) if lv == 2 else (n["id"] in region_bound)
            l3_direct_inherit = False
            subtree = False
            fb = False
            if lv == 2:
                if not direct:
                    fb = fallback(n)
                    if not fb:
                        subtree = l2_sub.get(n["id"], 0) > 0
            elif lv == 3:
                if not direct:
                    fb = fallback(n)
                    if not fb:
                        subtree = l3_sub.get(n["id"], 0) > 0
            else:
                l3 = ancestor_at(n["id"], 3)
                if not direct and l3 is not None:
                    l3_direct_inherit = l3 in region_bound
                if not direct and not l3_direct_inherit:
                    fb = fallback(n)
                    if not fb and l3 is not None:
                        subtree = l3_sub.get(l3, 0) > 0
            effective = direct or l3_direct_inherit or fb or subtree
            if direct:
                st["direct"] += 1
            if l3_direct_inherit:
                st["inherit_l3_direct"] += 1
            if fb:
                st["fallback"] += 1
            if subtree:
                st["subtree"] += 1
            if effective:
                st["effective"] += 1
            else:
                st["missing"] += 1
                reason = "no_source" if cc not in countries_with_postal else "source_gap"
                miss_by_reason[reason][lv] += 1
                miss_by_reason[reason]["total"] += 1
                if len(missing_samples[(lv, cc)]) < 3:
                    missing_samples[(lv, cc)].append(
                        (n["id"], n["name"], n["rt"], n["lat"]))
            cs = cc_agg[cc]
            cs["total"] += 1
            cs["effective" if effective else "missing"] += 1
            if direct:
                cs["direct"] += 1
            if effective and not direct:
                cs["derived"] += 1
            cl = cc_lv[(cc, lv)]
            cl["total"] += 1
            cl["effective" if effective else "missing"] += 1
            ts = type_stats[(lv, n["rt"])]
            ts["total"] += 1
            ts["effective" if effective else "missing"] += 1

        # 范围外/排除项说明
        cur.execute(
            "SELECT level, COUNT(*) FROM geo_region WHERE status=1 "
            "AND UPPER(COALESCE(region_type,''))='STREET' AND level IN (2,3,4) GROUP BY level"
        )
        street_excluded = {str(int(r[0])): int(r[1]) for r in cur.fetchall()}

        total_nodes = len(nodes)
        result = {
            "generated_at": time.strftime("%Y-%m-%d %H:%M:%S"),
            "sources": sources,
            "binding_backup": binding_backup,
            "scope": "enabled non-STREET nodes at levels 2,3,4 (geo_region)",
            "total_nodes": total_nodes,
            "street_excluded": street_excluded,
            "effective_nodes": sum(c["effective"] for c in stats.values()),
            "missing_nodes": sum(c["missing"] for c in stats.values()),
            "by_level": {
                f"L{lv}": {
                    "VN": dict(stats[(lv, "VN")]),
                    "other": dict(stats[(lv, "other")]),
                    "total": sum(c["total"] for (l, v), c in stats.items() if l == lv),
                    "effective": sum(c["effective"] for (l, v), c in stats.items() if l == lv),
                    "missing": sum(c["missing"] for (l, v), c in stats.items() if l == lv),
                    "direct": sum(c["direct"] for (l, v), c in stats.items() if l == lv),
                }
                for lv in (2, 3, 4)
            },
            "missing_reason": {k: dict(v) for k, v in miss_by_reason.items()},
            "countries": {
                cc: dict(c) for cc, c in sorted(cc_agg.items(), key=lambda kv: -kv[1]["missing"])
            },
            "missing_by_country_level": {
                f"{cc}:L{lv}": c["missing"] for (cc, lv), c in sorted(
                    cc_lv.items(), key=lambda kv: -kv[1]["missing"]) if c["missing"] > 0
            },
            "missing_by_type": {
                f"L{lv}:{rt}": dict(c) for (lv, rt), c in sorted(
                    type_stats.items(), key=lambda kv: -kv[1]["missing"]) if c["missing"] > 0
            },
            "missing_samples": {
                f"L{lv}:{cc}": samples for (lv, cc), samples in sorted(missing_samples.items()) if samples
            },
            "elapsed_s": round(time.time() - t0, 1),
        }

        if args.json:
            text = json.dumps(result, ensure_ascii=False, indent=2)
        else:
            lines = []
            lines.append("# 城市级（L2/L3/L4）节点邮编覆盖审计（只读）")
            lines.append(f"> 生成时间：{result['generated_at']}；库：{os.environ.get('MYSQL_DB', 'platform')}；"
                         f"范围：启用非 STREET 的 L2/L3/L4 节点（街道单列不计，L3 街道 {street_excluded.get('3', 0):,} / "
                         f"L4 街道 {street_excluded.get('4', 0):,} 行）")
            lines.append(f"> 数据源：{', '.join(sources)}"
                         + (f"；GEONAMES 绑定集还原自备份表 `{binding_backup}`（补全前基线）" if binding_backup else ""))
            lines.append(f"> 口径：effective = 直绑 ∪ L4继承(L3直绑) ∪ 名称回退 ∪ 子树聚合（L2/L3/L4，补全兜底）；"
                         f"缺失 = 以上均未命中（API 拿不到邮编）")
            lines.append("")
            lines.append(f"**总计：节点 {total_nodes:,}；有邮编 {result['effective_nodes']:,} "
                         f"({result['effective_nodes'] / max(total_nodes, 1):.1%})；"
                         f"缺邮编 {result['missing_nodes']:,} ({result['missing_nodes'] / max(total_nodes, 1):.1%})**")
            lines.append("")
            lines.append("## 按层级")
            lines.append("")
            lines.append("| 层级 | 总节点 | 有邮编 | 覆盖率 | 缺邮编 | 直绑 | 直绑率 | VN 总数/缺失 | 非 VN 总数/缺失 |")
            lines.append("|------|-------:|-------:|-------:|-------:|-----:|-------:|-------------:|----------------:|")
            for lv in (2, 3, 4):
                b = result["by_level"][f"L{lv}"]
                vn_c = stats[(lv, "VN")]
                ot_c = stats[(lv, "other")]
                lines.append(f"| L{lv} | {b['total']:,} | {b['effective']:,} | "
                             f"{b['effective'] / max(b['total'], 1):.1%} | {b['missing']:,} | {b['direct']:,} | "
                             f"{b['direct'] / max(b['total'], 1):.1%} | "
                             f"{vn_c.get('total', 0):,} / {vn_c.get('missing', 0):,} | "
                             f"{ot_c.get('total', 0):,} / {ot_c.get('missing', 0):,} |")
            lines.append("")
            lines.append("## 缺失原因分类")
            lines.append("")
            for reason, c in result["missing_reason"].items():
                label = "国家无任何邮编数据（no_source，无源可补）" if reason == "no_source" else "国家有邮编数据但该节点未覆盖（source_gap，源粒度/文字/坐标不足）"
                lines.append(f"- {label}：**{c.get('total', 0):,}**（L2 {c.get(2, c.get('2', 0)):,} / L3 {c.get(3, c.get('3', 0)):,} / L4 {c.get(4, c.get('4', 0)):,}）")
            lines.append("")
            lines.append("## 分国家缺失 Top 30（按缺失总数）")
            lines.append("")
            lines.append("| 国家 | 总节点 | 有邮编 | 直绑 | 派生补全 | 缺邮编 | 缺失率 |")
            lines.append("|------|-------:|-------:|-----:|---------:|-------:|-------:|")
            top = sorted(cc_agg.items(), key=lambda kv: -kv[1]["missing"])[:30]
            for cc, c in top:
                if c["missing"] == 0:
                    continue
                total = c["total"]
                lines.append(f"| {cc} | {total:,} | {c.get('effective', 0):,} | {c.get('direct', 0):,} | "
                             f"{c.get('derived', 0):,} | {c['missing']:,} | {c['missing'] / max(total, 1):.1%} |")
            lines.append("")
            lines.append("## 缺失明细（层级 × 国家，L2/L3/L4；非零）")
            lines.append("")
            for lv in (2, 3, 4):
                items = [(cc, cc_lv[(cc, lv)]["missing"], cc_lv[(cc, lv)]["total"])
                         for cc in cc_agg if cc_lv[(cc, lv)]["missing"] > 0]
                items.sort(key=lambda x: -x[1])
                seg = "、".join(f"{cc} {m:,}/{t:,}" for cc, m, t in items[:35])
                lines.append(f"- **L{lv}**（{sum(x[1] for x in items):,} 缺失 / {sum(x[2] for x in items):,} 节点）：{seg}"
                             + (" …" if len(items) > 35 else ""))
            lines.append("")
            lines.append("## 说明")
            lines.append("- 直绑：L2 `province_region_id` / L3/L4 `region_id` 直接命中的邮编行（含 VN 官方源、JP 官方源、GeoNames 绑定）。")
            lines.append("- 派生补全：未直绑但通过 L4 继承 L3 直绑、名称前缀回退、L3/L4/L2 子树聚合拿到邮编；不含编造数据。")
            lines.append("- `no_source` 表示该国在 `geo_postal_code` 中没有任何邮编行；`source_gap` 表示有源但该节点存在文字转写/坐标/源覆盖粒度缺口，需新增官方源或后续坐标/别名补全。")
            lines.append("- 街道（`region_type='STREET'`）不在本审计范围；其邮编通过父链 L3/L4 继承查询。")
            text = "\n".join(lines)

        print(text)
        if args.output:
            with open(args.output, "w", encoding="utf-8") as f:
                f.write(text + "\n")
            print(f"\n[written] {args.output}", file=sys.stderr)
        return 0
    finally:
        conn.close()


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        sys.exit(130)
