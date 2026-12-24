#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
城市级（L2/L3/L4）缺失邮编补全（GEO-004 高保/补全；默认 dry-run，--apply 前备份+批次台账）。

范围：只处理 `geo_postal_code.source='GEONAMES'` 的行，只写 `region_id` / `province_region_id`；
不改邮编、城市名、省名、经纬度、source。日本官方 KEN_ALL 由 `39_import_jp_official_postal.py`
单独导入（JP 行不在此重复处理）。

补全策略（保守、只用现有 GeoNames 真实邮编行；不编造邮编）：
  1. **同名节点消歧（name 阶段）**：对 `region_id IS NULL` 的行，用归一化城市名匹配同国/同省
     L3/L4 节点；若候选为「L3 与其下同名 L4」（如巴西 Acrelândia 市/区同名），绑定到 L3（城市）；
     唯一候选直接绑定；其余同名歧义跳过（不猜）。
  2. **坐标近邻（coord 阶段，可选 scipy）**：对仍未绑定且有经纬度的行，用 scipy cKDTree 在同国
     L3/L4 节点中找最近节点（≤ `--max-distance-km`，默认 8km；若行已有省份则限定同省）；
     仅当最近节点尚无直接绑定（region_id）时写入，避免无谓改动；绑定后同步推导 `province_region_id`。
  3. **省级回填**：对已绑定 `region_id` 但 `province_region_id IS NULL` 的行，按节点父链回填 L2。

配套 API（`GeoServiceImpl.lookupPostalByRegion`）已支持：
  - L2：省直绑 → 省名回退 → 后代区划子树聚合；
  - L3：市/县直绑 → 名称回退 → L4 子节点子树聚合；
  - L4：本节点直绑 → L3 直绑 → 名称回退 → L3 子树继承（JP 城市直绑 L3、MX 市镇聚合等）。

用法：
  python3 38_fill_city_postal.py                         # dry-run：统计可补全行/节点，不写库
  python3 38_fill_city_postal.py --apply --backup-suffix 20261225
  python3 38_fill_city_postal.py --apply --max-distance-km 8 --countries BR,MX,US
"""
import argparse
import math
import os
import re
import sys
import time
import unicodedata
from collections import Counter, defaultdict

import pymysql

try:
    import numpy as np
    from scipy.spatial import cKDTree
    HAS_SCIPY = True
except Exception:  # noqa: BLE001
    np = None
    cKDTree = None
    HAS_SCIPY = False

from geo_batch import finish_batch, start_batch

SPECIAL = str.maketrans({"đ": "d", "ð": "d", "ø": "o", "ł": "l", "ß": "ss",
                         "æ": "ae", "œ": "oe", "þ": "th"})
PREFIXES = ("thanh pho ", "tinh ", "phuong ", "xa ", "quan ",
            "huyen ", "thi tran ", "dac khu ", "tp ")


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


def connect():
    return pymysql.connect(
        host=os.environ.get("MYSQL_HOST", "127.0.0.1"),
        port=int(os.environ.get("MYSQL_PORT", "3306")),
        user=os.environ.get("MYSQL_USER", "platform"),
        password=os.environ.get("MYSQL_PASSWORD", "platform"),
        database=os.environ.get("MYSQL_DB", "platform"),
        charset="utf8mb4",
        autocommit=False,
    )


def xyz(lat, lon):
    la = np.radians(lat)
    lo = np.radians(lon)
    return np.column_stack([np.cos(la) * np.cos(lo), np.cos(la) * np.sin(lo), np.sin(la)])


class NodeIndex:
    def __init__(self, cur):
        cur.execute(
            "SELECT id, parent_id, country_code, level, region_type, name, name_en, name_ch, "
            "latitude, longitude, path FROM geo_region "
            "WHERE level BETWEEN 1 AND 4 AND UPPER(COALESCE(region_type,''))<>'STREET' AND status=1"
        )
        self.by_id = {}
        self.by_cc = defaultdict(list)
        self.key = defaultdict(list)
        self.l2_by_name = defaultdict(dict)
        for r in cur.fetchall():
            nid = int(r[0])
            n = {
                "id": nid, "pid": int(r[1] or 0), "cc": r[2], "level": int(r[3]),
                "rt": r[4], "name": r[5] or "", "name_en": r[6] or "", "name_ch": r[7] or "",
                "lat": float(r[8]) if r[8] is not None else None,
                "lon": float(r[9]) if r[9] is not None else None,
                "path": r[10] or "",
            }
            self.by_id[nid] = n
            if n["level"] in (2, 3, 4):
                self.by_cc[n["cc"]].append(n)
                for raw in (n["name"], n["name_en"], n["name_ch"]):
                    k = norm_name(raw)
                    if k:
                        self.key[(n["cc"], k)].append(n)
                if n["level"] == 2:
                    for raw in (n["name"], n["name_en"]):
                        k = norm_name(raw)
                        if k:
                            self.l2_by_name[n["cc"]].setdefault(k, set()).add(nid)
        self._l2_cache = {}

    def l2_of(self, nid):
        if nid in self._l2_cache:
            return self._l2_cache[nid]
        cur = nid
        for _ in range(7):
            n = self.by_id.get(cur)
            if not n:
                self._l2_cache[nid] = None
                return None
            if n["level"] == 2:
                self._l2_cache[nid] = cur
                return cur
            cur = n["pid"]
        self._l2_cache[nid] = None
        return None


def choose_name_candidate(cands):
    """同名候选消歧：唯一；或 L3 与其下同名 L4 → 取 L3；其余多候选返回 None。"""
    # 同名节点可能因 name/name_en 相同被重复收录，先按 id 去重；L2 不参与城市匹配
    uniq = {}
    for n in cands:
        if n["level"] in (3, 4):
            uniq.setdefault(n["id"], n)
    nodes = list(uniq.values())
    if not nodes:
        return None
    if len(nodes) == 1:
        return nodes[0]["id"]
    l3s = [n for n in nodes if n["level"] == 3]
    if len(l3s) == 1:
        l3 = l3s[0]
        if all(n["id"] == l3["id"] or (n["level"] == 4 and n["pid"] == l3["id"]) for n in nodes):
            return l3["id"]
    # 其余多候选（同名不同地）不猜
    return None


def stage_name(cur, idx, countries, applied, samples):
    """Stage 1：同名节点消歧（对 region_id IS NULL 行）。"""
    updates = {}
    stat = Counter()
    for cc in countries:
        if cc == "JP":
            continue
        cur.execute(
            "SELECT id, city_name_norm, province_name_norm FROM geo_postal_code "
            "WHERE source='GEONAMES' AND country_code=%s AND region_id IS NULL",
            (cc,),
        )
        rows = cur.fetchall()
        stat["rows_scanned"] += len(rows)
        for rid, cnorm, pnorm in rows:
            if not cnorm:
                stat["skip_empty"] += 1
                continue
            pnorm = pnorm or ""
            pid = None
            if pnorm:
                pids = idx.l2_by_name[cc].get(pnorm)
                if pids and len(pids) == 1:
                    pid = next(iter(pids))
            cands = [n for n in idx.key.get((cc, cnorm), []) if n["level"] in (3, 4)]
            if pid is not None:
                cands = [n for n in cands if idx.l2_of(n["id"]) == pid]
            if not cands:
                stat["unmatched"] += 1
                continue
            chosen = choose_name_candidate(cands)
            if chosen is None:
                stat["ambiguous"] += 1
                continue
            node = idx.by_id[chosen]
            prov = pid if pid is not None else idx.l2_of(chosen)
            updates[int(rid)] = (chosen, prov)
            stat["bound"] += 1
            applied.add(int(rid))
            if len(samples) < 12:
                samples.append((cc, int(rid), node["name"], node["level"]))
    return updates, stat


def stage_coord(cur, idx, countries, applied, bound_direct, max_km, samples):
    """Stage 2：坐标近邻绑定（仅缺失直接绑定的节点；限定同省）。"""
    updates = {}
    stat = Counter()
    cc_rows = Counter()
    cc_nodes = defaultdict(set)
    # 仅跳过「开始本阶段前」已直绑的节点；本阶段新覆盖的节点允许多条邮编行写入
    pre_bound = set(bound_direct)
    if not HAS_SCIPY:
        print("[coord] WARN scipy/numpy 不可用，跳过坐标近邻阶段（仅影响有坐标国家）")
        return updates, stat
    for cc in countries:
        if cc == "JP":
            continue
        nodes = [n for n in idx.by_cc.get(cc, []) if n["level"] in (3, 4)
                 and n["lat"] is not None and n["lon"] is not None]
        if not nodes:
            continue
        nids = np.array([n["id"] for n in nodes])
        lats = np.array([n["lat"] for n in nodes])
        lons = np.array([n["lon"] for n in nodes])
        tree = cKDTree(xyz(lats, lons))
        cur.execute(
            "SELECT id, city_name_norm, latitude, longitude, province_region_id FROM geo_postal_code "
            "WHERE source='GEONAMES' AND country_code=%s AND region_id IS NULL "
            "AND latitude IS NOT NULL AND longitude IS NOT NULL",
            (cc,),
        )
        rows = [r for r in cur.fetchall() if int(r[0]) not in applied]
        if not rows:
            continue
        stat["rows_scanned"] += len(rows)
        qpts = xyz(np.array([float(r[2]) for r in rows]), np.array([float(r[3]) for r in rows]))
        radius = max_km / 6371.0088
        dists, ii = tree.query(qpts, k=1, distance_upper_bound=radius)
        match_nid = np.where(np.isfinite(dists), nids[np.minimum(ii, len(nids) - 1)], -1)
        # 若最近节点已直绑则跳过；若行有省且最近节点不同省，则逐行找同省最近
        for k, r in enumerate(rows):
            rid = int(r[0])
            prov = int(r[4]) if r[4] is not None else None
            nid = int(match_nid[k])
            dist_km = float(dists[k] * 6371.0088) if np.isfinite(dists[k]) else None
            if nid > 0 and prov is not None and idx.l2_of(nid) != prov:
                d2, i2 = tree.query(qpts[k], k=min(24, len(nodes)), distance_upper_bound=radius)
                nid = -1
                for dd, jj in zip(np.atleast_1d(d2), np.atleast_1d(i2)):
                    if not np.isfinite(dd):
                        continue
                    cand = nodes[int(jj)]
                    if idx.l2_of(cand["id"]) == prov:
                        nid = cand["id"]
                        dist_km = float(dd * 6371.0088)
                        break
            if nid <= 0 or dist_km is None:
                stat["no_candidate"] += 1
                continue
            stat["within_radius"] += 1
            if nid in pre_bound:
                stat["target_already_bound"] += 1
                continue
            node = idx.by_id[nid]
            target_prov = prov if prov is not None else idx.l2_of(nid)
            updates[rid] = (nid, target_prov)
            bound_direct.add(nid)
            applied.add(rid)
            stat["bound_rows"] += 1
            stat["bound_nodes"] += 1
            cc_rows[cc] += 1
            cc_nodes[cc].add(nid)
            if len(samples) < 12:
                samples.append((cc, rid, node["name"], node["level"], round(dist_km, 2), r[1]))
    stat["unique_nodes"] = len({nid for s in cc_nodes.values() for nid in s})
    stat["by_country"] = {cc: (cc_rows[cc], len(cc_nodes[cc]))
                          for cc in sorted(cc_rows, key=lambda c: -cc_rows[c])}
    return updates, stat


def stage_province_backfill(cur, idx, countries, applied):
    """Stage 3：已绑定 region_id 但 province_region_id 为空的行，按父链回填 L2。"""
    updates = {}
    stat = Counter()
    for cc in countries:
        cur.execute(
            "SELECT id, region_id FROM geo_postal_code WHERE source='GEONAMES' AND country_code=%s "
            "AND region_id IS NOT NULL AND province_region_id IS NULL",
            (cc,),
        )
        for rid, reg in cur.fetchall():
            rid = int(rid)
            if rid in applied:
                continue
            prov = idx.l2_of(int(reg))
            if prov is None:
                stat["no_l2_ancestor"] += 1
                continue
            updates[rid] = (None, prov)  # region 保持原值（COALESCE）
            stat["bound"] += 1
    return updates, stat


def verify(sql_where=""):
    import pymysql as _p
    conn = connect()
    try:
        cur = conn.cursor()
        cur.execute(
            "SELECT COUNT(*) FROM geo_postal_code p WHERE p.source='GEONAMES' AND ("
            " (p.region_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM geo_region r WHERE r.id=p.region_id "
            "   AND r.country_code=p.country_code AND r.level IN (3,4)))"
            " OR (p.province_region_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM geo_region r WHERE r.id=p.province_region_id "
            "   AND r.country_code=p.country_code AND r.level=2)))"
        )
        return int(cur.fetchone()[0])
    finally:
        conn.close()


def main():
    ap = argparse.ArgumentParser(description="城市级缺失邮编补全（默认 dry-run）")
    ap.add_argument("--apply", action="store_true", help="备份 + 写库 + 批次台账")
    ap.add_argument("--backup-suffix", default="20261225")
    ap.add_argument("--countries", help="逗号分隔 ISO2（缺省=所有 GEONAMES 国家）")
    ap.add_argument("--max-distance-km", type=float, default=8.0)
    ap.add_argument("--skip-name", action="store_true")
    ap.add_argument("--skip-coord", action="store_true")
    ap.add_argument("--skip-province", action="store_true")
    args = ap.parse_args()
    t0 = time.time()
    conn = connect()
    cur = conn.cursor()
    batch_id = None
    bak = f"geo_postal_region_bak_{args.backup_suffix}_fill"
    try:
        idx = NodeIndex(cur)
        print(f"[index] nodes={len(idx.by_id)} elapsed={time.time() - t0:.1f}s", flush=True)
        if args.countries:
            countries = [c.strip().upper() for c in args.countries.split(",") if c.strip()]
        else:
            cur.execute("SELECT DISTINCT country_code FROM geo_postal_code WHERE source='GEONAMES' ORDER BY country_code")
            countries = [r[0] for r in cur.fetchall()]
        cur.execute("SELECT DISTINCT region_id FROM geo_postal_code WHERE region_id IS NOT NULL AND status=1")
        bound_direct = {int(r[0]) for r in cur.fetchall()}
        applied = set()
        all_updates = {}
        samples = []

        name_updates = {}
        if not args.skip_name:
            name_updates, s1 = stage_name(cur, idx, countries, applied, samples)
            all_updates.update(name_updates)
            print(f"[name] rows_scanned={s1['rows_scanned']} bound={s1['bound']} "
                  f"unmatched={s1['unmatched']} ambiguous={s1['ambiguous']} "
                  f"new_nodes={len(name_updates)} elapsed={time.time() - t0:.1f}s", flush=True)
            print(f"[name] samples: {samples[:6]}")

        coord_updates = {}
        if not args.skip_coord:
            coord_samples = []
            coord_updates, s2 = stage_coord(cur, idx, countries, applied, bound_direct,
                                            args.max_distance_km, coord_samples)
            all_updates.update(coord_updates)
            print(f"[coord] max_km={args.max_distance_km} rows_scanned={s2['rows_scanned']} "
                  f"within_radius={s2['within_radius']} already_bound={s2['target_already_bound']} "
                  f"bound_rows={s2['bound_rows']} unique_new_nodes={s2.get('unique_nodes', 0)} "
                  f"elapsed={time.time() - t0:.1f}s", flush=True)
            top_cc = sorted(s2.get("by_country", {}).items(), key=lambda kv: -kv[1][0])[:12]
            print(f"[coord] top countries (rows, nodes): {top_cc}", flush=True)
            print(f"[coord] samples: {coord_samples[:6]}")

        prov_updates = {}
        if not args.skip_province:
            prov_updates, s3 = stage_province_backfill(cur, idx, countries, applied)
            all_updates.update(prov_updates)
            print(f"[province] backfilled_rows={s3['bound']} no_l2_ancestor={s3['no_l2_ancestor']} "
                  f"elapsed={time.time() - t0:.1f}s", flush=True)

        cur.execute(
            "SELECT COUNT(*), SUM(region_id IS NOT NULL), SUM(province_region_id IS NOT NULL) "
            "FROM geo_postal_code WHERE source='GEONAMES'"
        )
        before = [int(x or 0) for x in cur.fetchone()]
        print(f"[plan] scheduled_updates={len(all_updates)} rows; before: geonames_rows={before[0]} "
              f"region_bound={before[1]} province_bound={before[2]}")
        if not args.apply:
            print("[dry-run] 未写库；加 --apply 才会备份并写入")
            return 0

        batch_id = start_batch(
            job="fill_city_postal", source="GEONAMES",
            target="geo_postal_code.region_id/province_region_id",
            params={"max_distance_km": args.max_distance_km, "backup": bak,
                    "countries": args.countries or "ALL", "version": "GEO-004"},
        )
        cur.execute(f"CREATE TABLE IF NOT EXISTS `{bak}` AS "
                    "SELECT id, country_code, region_id, province_region_id "
                    "FROM geo_postal_code WHERE source='GEONAMES'")
        conn.commit()
        cur.execute(f"SELECT COUNT(*) FROM `{bak}`")
        bak_rows = int(cur.fetchone()[0])
        print(f"[backup] {bak}: {bak_rows} rows (GEONAMES 绑定列原始值；已存在则保留)")
        cur.execute("CREATE TEMPORARY TABLE tmp_fill_bind ("
                    "id BIGINT NOT NULL PRIMARY KEY, region_id BIGINT NULL, province_region_id BIGINT NULL)")
        batch = []
        for rid, (reg, prov) in all_updates.items():
            batch.append((int(rid), reg, prov))
            if len(batch) >= 2000:
                cur.executemany("INSERT INTO tmp_fill_bind (id, region_id, province_region_id) VALUES (%s,%s,%s)", batch)
                batch.clear()
        if batch:
            cur.executemany("INSERT INTO tmp_fill_bind (id, region_id, province_region_id) VALUES (%s,%s,%s)", batch)
        cur.execute(
            "UPDATE geo_postal_code p JOIN tmp_fill_bind t ON p.id=t.id "
            "SET p.region_id = COALESCE(t.region_id, p.region_id), "
            "    p.province_region_id = COALESCE(t.province_region_id, p.province_region_id) "
            "WHERE p.source='GEONAMES'"
        )
        updated = int(cur.rowcount)
        print(f"[apply] JOIN UPDATE affected rows={updated} (uncommitted; verifying)", flush=True)
        bad = verify()
        cur.execute(
            "SELECT COUNT(*), SUM(region_id IS NOT NULL), SUM(province_region_id IS NOT NULL) "
            "FROM geo_postal_code WHERE source='GEONAMES'"
        )
        after = [int(x or 0) for x in cur.fetchone()]
        print(f"[verify] bad_refs={bad}; after: region_bound={after[1]} (+{after[1] - before[1]}), "
              f"province_bound={after[2]} (+{after[2] - before[2]})")
        if bad:
            conn.rollback()
            finish_batch(batch_id, "FAILED", rows_read=before[0], rows_written=0, rows_failed=bad,
                         backup_ref=f"table={bak} ({bak_rows} rows)", error=f"bad refs={bad}; rolled back")
            print("[verify] FAILED 悬空引用，已回滚本次事务")
            return 2
        conn.commit()
        finish_batch(batch_id, "SUCCESS", rows_read=before[0], rows_written=updated,
                     rows_skipped=before[0] - updated, rows_failed=0,
                     backup_ref=f"table={bak} ({bak_rows} rows); region={before[1]}->{after[1]}, province={before[2]}->{after[2]}")
        print(f"[batch] geo_import_batch id={batch_id} SUCCESS; elapsed={time.time() - t0:.1f}s")
        print("[next] 清缓存 platform:geo:postal:*；运行 37_audit_city_postal.py 与 31_geo_data_audit.py")
        return 0
    except Exception as e:
        try:
            conn.rollback()
        except Exception:
            pass
        if batch_id:
            finish_batch(batch_id, "FAILED", error=str(e))
        print(f"[error] {e}", file=sys.stderr)
        raise
    finally:
        conn.close()


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        sys.exit(130)
