#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
日本郵便 郵便番号データ（公式 KEN_ALL）导入 + 城市节点直绑（GEO-004 高保/补全）。

背景：GeoNames 日本邮编为拉丁转写（Kita Ku / Sapporo），而 `geo_region` 日本节点是汉字
（札幌市 / 千代田区 / 飯田橋），旧绑定 Japan region=0，JP L3/L4 大面积缺邮编。
本脚本导入日本郵便官方 KEN_ALL（Shift_JIS CSV，约 12.5 万行），并按都道府県/市区町村/町域
直接绑定到 `geo_region` JP L2/L3/L4（`region_id` 优先 L4，其次 L3；`province_region_id`=L2），
使 L3 直绑、L4 直接绑定或从 L3 继承（API 支持），基本补齐日本城市级邮编。

数据来源（官方）：https://www.post.japanpost.jp/zipcode/download.html
  KEN_ALL: https://www.post.japanpost.jp/service/search/zipcode/download/kogaki/zip/ken_all.zip
  读取规则遵循日本郵便「郵便番号データの説明」；仅内部数据补全使用，来源列标注 `JP_JAPANPOST_2026`，
  不修改/不删除原有 GeoNames JP 行（两源并存，查询结果按 source 区分）。

用法：
  python3 39_import_jp_official_postal.py                       # dry-run：解析+映射统计，不写库
  python3 39_import_jp_official_postal.py --apply --backup-suffix 20261225
  python3 39_import_jp_official_postal.py --apply --zip /tmp/jp_official/ken_all.zip
"""
import argparse
import csv
import io
import os
import re
import sys
import time
import unicodedata
import urllib.request
import zipfile

import pymysql

from geo_batch import finish_batch, start_batch

SOURCE = "JP_JAPANPOST_2026"
SOURCE_URL = "https://www.post.japanpost.jp/service/search/zipcode/download/kogaki/zip/ken_all.zip"
SOURCE_HOMEPAGE = "https://www.post.japanpost.jp/zipcode/download.html"
DEFAULT_ZIP = "/tmp/jp_official/ken_all.zip"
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


def load_ken_rows(zip_path):
    if not os.path.exists(zip_path):
        print(f"[download] {SOURCE_URL} -> {zip_path}")
        os.makedirs(os.path.dirname(zip_path) or ".", exist_ok=True)
        urllib.request.urlretrieve(SOURCE_URL, zip_path)
    if zip_path.lower().endswith(".zip"):
        with zipfile.ZipFile(zip_path) as zf:
            names = [n for n in zf.namelist() if n.upper().endswith(".CSV")]
            if not names:
                raise SystemExit(f"zip 内无 CSV: {zip_path}")
            raw = zf.read(names[0])
    else:
        raw = open(zip_path, "rb").read()
    # 官方为 Shift_JIS(CP932)；逐字节保留原始数据，不修改字段
    text = raw.decode("cp932", errors="replace")
    return list(csv.reader(io.StringIO(text)))


def build_index(cur):
    cur.execute(
        "SELECT id, parent_id, level, name, name_en FROM geo_region "
        "WHERE country_code='JP' AND level IN (2,3,4) "
        "AND UPPER(COALESCE(region_type,''))<>'STREET' AND status=1"
    )
    l2 = {}
    l3_by_l2 = {}
    l4_by_l3 = {}
    by_id = {}
    for nid, pid, lv, name, name_en in cur.fetchall():
        nid = int(nid)
        pid = int(pid or 0)
        lv = int(lv)
        by_id[nid] = (lv, pid, name or "", name_en or "")
        if lv == 2:
            l2[(name or "").strip()] = nid
        elif lv == 3:
            l3_by_l2.setdefault(pid, []).append((nid, (name or "").strip()))
        elif lv == 4:
            l4_by_l3.setdefault(pid, []).append((nid, (name or "").strip()))
    # sort L3 by name length desc for prefix matching; L4 maps normalized names
    l3_sorted = {pid: sorted(arr, key=lambda x: -len(x[1])) for pid, arr in l3_by_l2.items()}
    l4_norm = {}
    for pid, arr in l4_by_l3.items():
        d = {}
        for nid, name in arr:
            k = norm_name(name)
            if k and k not in d:
                d[k] = (nid, name)
        l4_norm[pid] = d
    return by_id, l2, l3_sorted, l4_norm


def l2_ancestor(by_id, nid):
    cur = nid
    for _ in range(6):
        if cur not in by_id:
            return None
        lv, pid, _, _ = by_id[cur]
        if lv == 2:
            return cur
        cur = pid
    return None


def match_l3(l3_sorted, l2_id, city):
    arr = l3_sorted.get(l2_id, [])
    if not arr:
        return None
    cands = [city]
    if "郡" in city:
        cands.append(city.split("郡", 1)[1])
    for cand in cands:
        if not cand:
            continue
        for nid, name in arr:
            if name == cand or cand.startswith(name):
                return nid
    # 岛屿前缀（如 三宅島三宅村 → 三宅村、八丈島八丈町 → 八丈町）：同县内唯一后缀命中
    for cand in cands:
        if len(cand) < 2:
            continue
        hits = [nid for nid, name in arr if len(name) >= 2 and cand.endswith(name)]
        if len(set(hits)) == 1:
            return hits[0]
        hits = [nid for nid, name in arr if len(name) >= 2 and name.endswith(cand)]
        if len(set(hits)) == 1:
            return hits[0]
    return None


def base_town(t):
    return re.sub(r"（.*?）|\(.*?\)", "", t).strip()


def match_l4(l4_map, l3_id, town):
    if not town or town == "以下に掲載がない場合":
        return None
    d = l4_map.get(l3_id, {})
    if not d:
        return None
    cands = [town, base_town(town)]
    for cand in cands:
        k = norm_name(cand)
        if k and k in d:
            return d[k][0]
        k2 = norm_name(cand.replace("ヶ", "ケ").replace("ヶ", "ケ"))
        if k2 and k2 in d:
            return d[k2][0]
    # 前缀/包含：按规范化名匹配，唯一则取
    for cand in cands:
        k = norm_name(cand)
        if not k or len(k) < 2:
            continue
        hits = []
        for nk, (nid, name) in d.items():
            if nk and (nk == k or nk.startswith(k) or k.startswith(nk) or k in nk or nk in k):
                hits.append(nid)
        uniq = list(dict.fromkeys(hits))
        if len(uniq) == 1:
            return uniq[0]
    return None


def build_rows(ken_rows, by_id, l2, l3_sorted, l4_norm):
    rows = []
    seen = set()
    stat = {"ken_rows": 0, "skip_bad": 0, "skip_empty_postal": 0,
            "matched_l2": 0, "matched_l3": 0, "matched_l4": 0,
            "unmatched_city": 0, "unmatched_pref": 0, "dup": 0}
    unmatched_city = []
    for r in ken_rows:
        stat["ken_rows"] += 1
        if len(r) < 9:
            stat["skip_bad"] += 1
            continue
        gov_code = (r[0] or "").strip()
        postal = (r[2] or "").strip()
        pref = (r[6] or "").strip()
        city = (r[7] or "").strip()
        town = (r[8] or "").strip()
        if not postal:
            stat["skip_empty_postal"] += 1
            continue
        if not pref:
            stat["skip_bad"] += 1
            continue
        pid = l2.get(pref)
        if pid is None:
            for name, nid in l2.items():
                if pref.startswith(name) or name.startswith(pref):
                    pid = nid
                    break
        if pid is None:
            stat["unmatched_pref"] += 1
            continue
        stat["matched_l2"] += 1
        cid = match_l3(l3_sorted, pid, city)
        if cid is None:
            stat["unmatched_city"] += 1
            if len(unmatched_city) < 12:
                unmatched_city.append((pref, city, town))
            continue
        stat["matched_l3"] += 1
        tid = match_l4(l4_norm, cid, town)
        if tid is not None:
            stat["matched_l4"] += 1
        region_id = tid if tid is not None else cid
        # city_name：有町域用 市区町村+町域（便于 country+city 前缀查询与唯一键去重），否则仅市区町村
        city_name = (city + town) if (town and town != "以下に掲載がない場合") else city
        city_norm = norm_name(city_name)
        prov_norm = norm_name(pref)
        if not city_norm:
            city_name = city
            city_norm = norm_name(city_name)
        key = (postal, city_norm, prov_norm)
        if key in seen:
            stat["dup"] += 1
            continue
        seen.add(key)
        rows.append((postal, city_name, city_norm, pref, prov_norm, region_id, pid, gov_code))
    return rows, stat, unmatched_city


def ensure_source(cur):
    cur.execute(
        "INSERT INTO geo_postal_source "
        "(code, country_code, name, source_type, official, license, homepage, priority, enabled, notes) "
        "VALUES (%s,'JP','日本郵便 郵便番号データ（公式 KEN_ALL）','OFFICIAL',1,"
        "'日本郵便 郵便番号データ利用規約',"
        "%s,110,1,%s) ON DUPLICATE KEY UPDATE "
        "name=VALUES(name), source_type=VALUES(source_type), official=VALUES(official), "
        "license=VALUES(license), homepage=VALUES(homepage), priority=VALUES(priority), "
        "enabled=VALUES(enabled), notes=VALUES(notes)",
        (SOURCE, SOURCE_HOMEPAGE,
         "公式 KEN_ALL（2026-11-25 更新）; 47 都道府県; 市区町村/町域汉字直绑 L3/L4; 与 GeoNames 并存"),
    )


def main():
    ap = argparse.ArgumentParser(description="导入日本郵便官方 KEN_ALL 并按汉字直绑 JP L2/L3/L4（默认 dry-run）")
    ap.add_argument("--apply", action="store_true", help="备份旧行 + 写库 + 批次台账")
    ap.add_argument("--zip", default=DEFAULT_ZIP, help="KEN_ALL zip 或 CSV 路径（缺省自动下载）")
    ap.add_argument("--backup-suffix", default="20261225")
    ap.add_argument("--batch-size", type=int, default=2000)
    args = ap.parse_args()
    t0 = time.time()
    conn = connect()
    cur = conn.cursor()
    batch_id = None
    bak = f"geo_postal_jp_bak_{args.backup_suffix}"
    try:
        by_id, l2, l3_sorted, l4_norm = build_index(cur)
        print(f"[index] JP nodes={len(by_id)} L2={len(l2)} L3={sum(len(v) for v in l3_sorted.values())} "
              f"L4={sum(len(v) for v in l4_norm.values())}", flush=True)
        ken = load_ken_rows(args.zip)
        rows, stat, unmatched = build_rows(ken, by_id, l2, l3_sorted, l4_norm)
        print(f"[parse] ken_rows={stat['ken_rows']} rows={len(rows)} matched L3={stat['matched_l3']} "
              f"L4={stat['matched_l4']} unmatched_city={stat['unmatched_city']} "
              f"unmatched_pref={stat['unmatched_pref']} dup={stat['dup']} skip_bad={stat['skip_bad']}")
        if unmatched:
            print(f"[parse] unmatched city sample: {unmatched[:6]}")
        l3_set = {r[5] for r in rows if by_id.get(r[5], (0,))[0] == 3}
        l4_set = {r[5] for r in rows if by_id.get(r[5], (0,))[0] == 4}
        print(f"[project] direct L3={len(l3_set)}/{sum(len(v) for v in l3_sorted.values())}, "
              f"direct L4={len(l4_set)}/{sum(len(v) for v in l4_norm.values())}")
        if not args.apply:
            print("[dry-run] 未写库；加 --apply 才会备份并导入")
            return 0

        batch_id = start_batch(
            job="jp_official_import", source=SOURCE, target="geo_postal_code[JP]",
            params={"zip": os.path.abspath(args.zip), "rows": len(rows), "backup": bak,
                    "ken_rows": stat["ken_rows"], "version": "GEO-004"},
        )
        cur.execute(f"CREATE TABLE IF NOT EXISTS `{bak}` AS "
                    "SELECT * FROM geo_postal_code WHERE source=%s", (SOURCE,))
        conn.commit()
        cur.execute(f"SELECT COUNT(*) FROM `{bak}`")
        bak_rows = int(cur.fetchone()[0])
        ensure_source(cur)
        cur.execute("DELETE FROM geo_postal_code WHERE source=%s AND country_code='JP'", (SOURCE,))
        sql = ("INSERT IGNORE INTO geo_postal_code "
               "(country_code, postal_code, city_name, city_name_norm, province_name, province_name_norm, "
               " region_id, province_region_id, source, source_id, status) "
               "VALUES ('JP',%s,%s,%s,%s,%s,%s,%s,%s,%s,1)")
        batch = []
        for postal, city_name, city_norm, pref, prov_norm, rid, pid, gov in rows:
            batch.append((postal, city_name, city_norm, pref, prov_norm, rid, pid, SOURCE, gov))
            if len(batch) >= args.batch_size:
                cur.executemany(sql, batch)
                batch.clear()
        if batch:
            cur.executemany(sql, batch)
        conn.commit()
        cur.execute("SELECT COUNT(*) FROM geo_postal_code WHERE source=%s AND country_code='JP'", (SOURCE,))
        written = int(cur.fetchone()[0])
        cur.execute("SELECT COUNT(*) FROM geo_postal_code WHERE source=%s AND country_code='JP' "
                    "AND (region_id IS NULL OR province_region_id IS NULL)", (SOURCE,))
        bad = int(cur.fetchone()[0])
        cur.execute("SELECT COUNT(*) FROM geo_postal_code p WHERE p.source=%s AND p.region_id IS NOT NULL "
                    "AND NOT EXISTS (SELECT 1 FROM geo_region r WHERE r.id=p.region_id AND r.country_code='JP' "
                    " AND r.level IN (3,4))", (SOURCE,))
        bad_ref = int(cur.fetchone()[0])
        if bad or bad_ref:
            conn.rollback()
            finish_batch(batch_id, "FAILED", rows_read=stat["ken_rows"], rows_written=0,
                         rows_failed=bad + bad_ref, backup_ref=f"table={bak} ({bak_rows} rows)",
                         error=f"bad rows={bad}, bad_ref={bad_ref}")
            print(f"[verify] FAILED bad={bad} bad_ref={bad_ref}; rolled back")
            return 2
        finish_batch(batch_id, "SUCCESS", rows_read=stat["ken_rows"], rows_written=written,
                     rows_skipped=stat["dup"] + stat["unmatched_city"] + stat["unmatched_pref"] + stat["skip_bad"],
                     rows_failed=0, backup_ref=f"table={bak} ({bak_rows} rows)")
        print(f"[done] {SOURCE}: written={written}, backup={bak}({bak_rows}), "
              f"l3_direct={len(l3_set)}, l4_direct={len(l4_set)}, batch={batch_id}, elapsed={time.time() - t0:.1f}s")
        print("[next] 重启/清缓存 platform:geo:postal:* 后生效；再跑 38/37 与 31 巡检")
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
