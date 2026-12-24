#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
非 VN 邮编节点绑定（GEO-004，P0-3 剩余）：把 `geo_postal_code`（source=GEONAMES）的
省份/城市名匹配到 `geo_region` 的 L2（省/州）与 L3/L4（城市/区县/居民点）节点，
回填 `province_region_id` / `region_id`，使非 VN 也能按区划节点检索与做 IP/地址分析。

匹配规则（保守、只做可核验的映射；不改邮编/城市/省名等原始数据）：
  1. 省：按 `province_name_norm` 匹配同国 L2 的 name/name_en/name_ch 归一化键；仅唯一命中才绑定。
  2. 市：按 `city_name_norm` 匹配同国 L3/L4 非 STREET 节点（排除街道），优先限定在已匹配的 L2 子树内；
     多个同名候选时，用邮编行坐标取最近候选（默认 ≤200km 才接受，否则视为歧义跳过）；
     省未命中时仅接受全国唯一候选或坐标最近且 ≤200km；无坐标且多候选不猜。
  3. 只写 `province_region_id` / `region_id`；甘肃/邮编/城市名/省名/经纬度/source 原样不动。
  4. `--apply` 前自动建备份表 `geo_postal_region_bak_<suffix>`（幂等，不覆盖已有备份）并记录
     `geo_import_batch`；写库使用临时表 + 单条 JOIN UPDATE，全部在一个事务内。

用法：
  python3 34_bind_postal_regions.py                    # dry-run：统计可绑定覆盖率，不写库
  python3 34_bind_postal_regions.py --apply            # 备份 + 绑定 + 校验 + 批次台账
  python3 34_bind_postal_regions.py --apply --countries US,CA,GB,JP,KR
  python3 34_bind_postal_regions.py --apply --backup-suffix 20261225 --max-distance-km 200
"""
import argparse
import math
import os
import re
import sys
import time
import unicodedata

import pymysql

from geo_batch import finish_batch, start_batch

BAK_NAME = "geo_postal_region_bak_{suffix}"
SPECIAL = str.maketrans({"đ": "d", "ð": "d", "ø": "o", "ł": "l", "ß": "ss",
                         "æ": "ae", "œ": "oe", "þ": "th"})
PREFIXES = ("thanh pho ", "tinh ", "phuong ", "xa ", "quan ",
            "huyen ", "thi tran ", "dac khu ", "tp ")


def norm_name(name):
    """与 PostalCodeNormalizer / 30/32/34 完全一致（不 NFC 重组；查询与入库同为 NFD/保留）。"""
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


def connect(autocommit=False):
    return pymysql.connect(
        host=os.environ.get("MYSQL_HOST", "127.0.0.1"),
        port=int(os.environ.get("MYSQL_PORT", "3306")),
        user=os.environ.get("MYSQL_USER", "platform"),
        password=os.environ.get("MYSQL_PASSWORD", "platform"),
        database=os.environ.get("MYSQL_DB", "platform"),
        charset="utf8mb4",
        autocommit=autocommit,
    )


def haversine_km(lat1, lon1, lat2, lon2):
    if lat1 is None or lon1 is None or lat2 is None or lon2 is None:
        return None
    r = 6371.0088
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp = p2 - p1
    dl = math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.asin(min(1.0, math.sqrt(a)))


def table_exists(cur, name):
    cur.execute(
        "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=%s",
        (name,),
    )
    return cur.fetchone()[0] > 0


def build_country_index(cur, country):
    """加载某国 L2 与 L3/L4 非街道节点索引。"""
    cur.execute(
        "SELECT id, name, name_en, name_ch, latitude, longitude FROM geo_region "
        "WHERE country_code=%s AND level=2 AND status=1",
        (country,),
    )
    prov_map = {}
    for pid, name, name_en, name_ch, lat, lon in cur.fetchall():
        for raw in (name, name_en, name_ch):
            k = norm_name(raw)
            if k:
                prov_map.setdefault(k, set()).add(int(pid))
    # L3/L4 非街道；按父链求真实 L2 祖先（不能用 path 第 2 段：PT 等存在 L3 直挂 L1 的混合层级）
    # l2_id：父级为 L2 → 父；父为 L3 且祖父为 L2 → 祖父；否则 0（无 L2 祖先，不猜）
    cur.execute(
        "SELECT r.id, r.level, r.name, r.name_en, r.name_ch, r.latitude, r.longitude, "
        "CASE WHEN p.level = 2 THEN p.id WHEN gp.level = 2 THEN gp.id ELSE 0 END AS l2_id "
        "FROM geo_region r "
        "LEFT JOIN geo_region p ON p.id = r.parent_id "
        "LEFT JOIN geo_region gp ON gp.id = p.parent_id "
        "WHERE r.country_code=%s AND r.level IN (3,4) "
        "AND UPPER(COALESCE(r.region_type,'')) <> 'STREET' AND r.status=1",
        (country,),
    )
    by_key = {}
    for nid, level, name, name_en, name_ch, lat, lon, l2_id in cur.fetchall():
        node = (int(nid), int(level), int(l2_id or 0),
                float(lat) if lat is not None else None, float(lon) if lon is not None else None)
        seen = set()
        for raw in (name, name_en, name_ch):
            k = norm_name(raw)
            if k and k not in seen:
                seen.add(k)
                by_key.setdefault(k, []).append(node)
    return prov_map, by_key


def choose_city(cands, lat, lon, max_km, province_known):
    """从候选 L3/L4 节点中选一个；返回 (node|None, reason)。"""
    if not cands:
        return None, "no_city_candidate"
    if len(cands) == 1:
        return cands[0], "unique"
    if lat is None or lon is None:
        return None, "ambiguous_no_coord"
    best = None
    best_d = None
    for node in cands:
        d = haversine_km(lat, lon, node[3], node[4])
        if d is None:
            continue
        if best_d is None or d < best_d:
            best, best_d = node, d
    if best is None or best_d is None:
        return None, "ambiguous_no_node_coord"
    if best_d > max_km:
        return None, "nearest_too_far"
    # 最近两个候选几乎等距 → 视为歧义（避免跨州/跨国误绑）
    near = [c for c in cands if (haversine_km(lat, lon, c[3], c[4]) or 1e9) <= max(best_d * 1.2, 5.0)]
    if len(near) > 1 and not province_known:
        return None, "ambiguous_close"
    return best, "nearest"


def bind_country(cur, country, max_km, apply, tmp_stats, progress_every=200000):
    prov_map, by_key = build_country_index(cur, country)
    cur.execute("SELECT COUNT(*) FROM geo_postal_code WHERE source='GEONAMES' AND country_code=%s", (country,))
    total = int(cur.fetchone()[0])
    if total == 0:
        return {"total": 0}
    # 按国读取全量行（单国上限约 20.7 万行，fetchall 内存可控；避免与临时表写入共用流式游标）
    cur.execute(
        "SELECT id, province_name_norm, city_name_norm, latitude, longitude "
        "FROM geo_postal_code WHERE source='GEONAMES' AND country_code=%s ORDER BY id",
        (country,),
    )
    rows = cur.fetchall()
    batch = []
    n = 0
    prov_bound = region_bound = 0
    city_unmatched = city_ambiguous = 0
    reasons = {}
    for rid, pnorm, cnorm, lat, lon in rows:
        n += 1
        pnorm = (pnorm or "").strip()
        cnorm = (cnorm or "").strip()
        latf = float(lat) if lat is not None else None
        lonf = float(lon) if lon is not None else None
        p_ids = prov_map.get(pnorm) if pnorm else None
        p_id = None
        if p_ids and len(p_ids) == 1:
            p_id = next(iter(p_ids))
        region_id = None
        reason = "no_city"
        if cnorm:
            cands = by_key.get(cnorm, [])
            if p_id is not None:
                # 省份已匹配：城市只在所属 L2 子树内匹配（不跨省回退，避免 province/region 归属矛盾）
                cands = [c for c in cands if c[2] == p_id]
            node, reason = choose_city(cands, latf, lonf, max_km, p_id is not None)
            if node is not None:
                region_id = node[0]
                if p_id is None and node[2]:
                    p_id = node[2]
        if p_id is not None:
            prov_bound += 1
        if region_id is not None:
            region_bound += 1
        elif cnorm:
            city_unmatched += 1
            if reason in ("ambiguous_no_coord", "ambiguous_no_node_coord", "ambiguous_close"):
                city_ambiguous += 1
        if reason:
            reasons[reason] = reasons.get(reason, 0) + 1
        if apply and (p_id is not None or region_id is not None):
            batch.append((int(rid), region_id, p_id))
            if len(batch) >= 2000:
                cur.executemany("INSERT INTO tmp_postal_bind (id, region_id, province_region_id) VALUES (%s,%s,%s)", batch)
                batch.clear()
        if n % progress_every == 0:
            print(f"  [{country}] scanned {n}/{total} rows, prov_bound={prov_bound}, region_bound={region_bound}", flush=True)
    del rows
    if apply and batch:
        cur.executemany("INSERT INTO tmp_postal_bind (id, region_id, province_region_id) VALUES (%s,%s,%s)", batch)
    return {
        "total": total, "province_bound": prov_bound, "region_bound": region_bound,
        "city_unmatched": city_unmatched, "city_ambiguous": city_ambiguous,
        "reasons": reasons,
    }


def main():
    ap = argparse.ArgumentParser(description="绑定非 VN 邮编到区划节点（默认 dry-run）")
    ap.add_argument("--apply", action="store_true", help="备份 + 写入 province_region_id/region_id")
    ap.add_argument("--countries", help="逗号分隔 ISO2；缺省=所有含 GEONAMES 邮编的国家")
    ap.add_argument("--max-distance-km", type=float, default=200.0, help="多候选/回退时最大接受距离（默认 200km）")
    ap.add_argument("--backup-suffix", default="20261225", help="备份表后缀（默认 20261225）")
    ap.add_argument("--progress-every", type=int, default=200000, help="扫描进度打印间隔（行）")
    args = ap.parse_args()

    t0 = time.time()
    conn = connect(autocommit=False)
    cur = conn.cursor()
    try:
        if args.countries:
            countries = [c.strip().upper() for c in args.countries.split(",") if c.strip()]
        else:
            cur.execute(
                "SELECT DISTINCT country_code FROM geo_postal_code WHERE source='GEONAMES' ORDER BY country_code"
            )
            countries = [r[0] for r in cur.fetchall()]
        print(f"[bind] countries={len(countries)} mode={'APPLY' if args.apply else 'DRY-RUN'} max_km={args.max_distance_km}")

        bak = BAK_NAME.format(suffix=args.backup_suffix)
        batch_id = None
        if args.apply:
            conn.commit()
            cur.execute(f"CREATE TABLE IF NOT EXISTS {bak} AS "
                        "SELECT id, country_code, source, province_region_id, region_id "
                        "FROM geo_postal_code WHERE source='GEONAMES'")
            conn.commit()
            cur.execute(f"SELECT COUNT(*) FROM {bak}")
            bak_rows = int(cur.fetchone()[0])
            print(f"[backup] {bak}: {bak_rows} rows (GEONAMES 绑定列原始值；已存在则保留不覆盖)")
            batch_id = start_batch(
                job="bind_postal_regions", source="GEONAMES",
                target="geo_postal_code.region_id/province_region_id",
                params={"countries": countries, "max_distance_km": args.max_distance_km,
                        "backup": bak, "version": "GEO-004"},
            )
            cur.execute("CREATE TEMPORARY TABLE tmp_postal_bind ("
                        "id BIGINT NOT NULL PRIMARY KEY, region_id BIGINT NULL, province_region_id BIGINT NULL)")
        else:
            bak_rows = None

        agg = {"total": 0, "province_bound": 0, "region_bound": 0, "city_unmatched": 0, "city_ambiguous": 0}
        per_country = []
        for country in countries:
            stats = bind_country(cur, country, args.max_distance_km, args.apply,
                                 None, max(1, args.progress_every))
            if stats["total"] == 0:
                continue
            per_country.append((country, stats))
            for k in ("total", "province_bound", "region_bound", "city_unmatched", "city_ambiguous"):
                agg[k] += int(stats.get(k, 0))
            print(f"  [{country}] total={stats['total']} prov={stats['province_bound']} "
                  f"region={stats['region_bound']} city_unmatched={stats['city_unmatched']} "
                  f"ambiguous={stats['city_ambiguous']}", flush=True)
        if args.apply:
            # 全部国家写入临时表后，一次性 JOIN UPDATE（避免按国重复更新同一批临时行）
            cur.execute(
                "UPDATE geo_postal_code p JOIN tmp_postal_bind t ON p.id=t.id "
                "SET p.region_id = COALESCE(t.region_id, p.region_id), "
                "    p.province_region_id = COALESCE(t.province_region_id, p.province_region_id) "
                "WHERE p.source='GEONAMES'"
            )
            updated = int(cur.rowcount)
            print(f"[apply] JOIN UPDATE affected rows={updated} (uncommitted; verify before commit)", flush=True)
            # 校验：悬空引用 / 覆盖率（在同一事务内校验；失败则 rollback，避免脏绑定）
            cur.execute(
                "SELECT COUNT(*), SUM(province_region_id IS NOT NULL), SUM(region_id IS NOT NULL) "
                "FROM geo_postal_code WHERE source='GEONAMES'"
            )
            tot_after, prov_after, reg_after = [int(x or 0) for x in cur.fetchone()]
            cur.execute(
                "SELECT COUNT(*) FROM geo_postal_code p WHERE p.source='GEONAMES' "
                "AND p.region_id IS NOT NULL AND NOT EXISTS ("
                "  SELECT 1 FROM geo_region r WHERE r.id=p.region_id AND r.country_code=p.country_code AND r.level IN (3,4))"
            )
            bad_region = int(cur.fetchone()[0])
            cur.execute(
                "SELECT COUNT(*) FROM geo_postal_code p WHERE p.source='GEONAMES' "
                "AND p.province_region_id IS NOT NULL AND NOT EXISTS ("
                "  SELECT 1 FROM geo_region r WHERE r.id=p.province_region_id AND r.country_code=p.country_code AND r.level=2)"
            )
            bad_prov = int(cur.fetchone()[0])
            print(f"[verify] GEONAMES rows={tot_after} province_bound={prov_after} region_bound={reg_after} "
                  f"bad_region={bad_region} bad_province={bad_prov}")
            if bad_region or bad_prov:
                conn.rollback()
                finish_batch(batch_id, "FAILED", rows_read=agg["total"], rows_written=0,
                             rows_failed=bad_region + bad_prov, backup_ref=bak,
                             error=f"bad refs region={bad_region}, province={bad_prov}; rolled back")
                print("[verify] FAILED 悬空引用，已回滚本次事务")
                return 2
            conn.commit()
            finish_batch(batch_id, "SUCCESS", rows_read=agg["total"],
                         rows_written=updated,
                         rows_skipped=agg["city_unmatched"], rows_failed=0,
                         backup_ref=f"table={bak} ({bak_rows} rows); batch query=scripts/geo/34_bind_postal_regions.py")
            print(f"[batch] geo_import_batch id={batch_id} SUCCESS")
        else:
            print("[dry-run] 未写库；加 --apply 才会建备份并回填 region_id/province_region_id")
        print(f"[summary] rows={agg['total']} province_bound={agg['province_bound']} "
              f"region_bound={agg['region_bound']} (province {agg['province_bound'] / max(agg['total'], 1):.1%}, "
              f"region {agg['region_bound'] / max(agg['total'], 1):.1%}) elapsed={time.time() - t0:.1f}s")
        return 0
    except Exception as e:
        try:
            conn.rollback()
        except Exception:
            pass
        print(f"[ERROR] {e}", file=sys.stderr)
        raise
    finally:
        conn.close()


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        print("interrupted", file=sys.stderr)
        sys.exit(130)
