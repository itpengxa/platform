#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
官方邮编数据源导入框架（GEO-004，P0-3「官方化」）。

背景：非 VN 邮编当前为 GeoNames（社区源，仅兜底）；官方源需逐国获取并核验许可/版本。
本脚本提供统一、可审计的官方源接入入口，避免逐国再写一次性脚本：
  - 官方源须先登记在 `geo_postal_source`（official=1，见 Flyway V10）；
  - 输入统一 CSV（UTF-8，表头）：
      postal_code,city_name,province_name[,latitude,longitude,source_id]
    （可含额外列，忽略；空邮编/空城市行跳过并计数；重复由唯一键去重）；
  - `--apply` 前自动备份同国同源旧行到 `geo_postal_official_bak_<suffix>_<cc>`，
    事务内删旧源+批量写入（source=--source-code，source_id 可空），并记录 `geo_import_batch`；
  - 归一化与 `PostalCodeNormalizer`/30/31 完全一致；不改其它来源/国家数据。
  - 导入后请运行 `34_bind_postal_regions.py` 回填节点，并清 `platform:geo:postal:*` 缓存。

用法：
  python3 36_import_official_postal.py --country JP --source-code JP_JAPANPOST_2026 \
      --csv /path/jp_postal.csv                          # dry-run
  python3 36_import_official_postal.py --country JP --source-code JP_JAPANPOST_2026 \
      --csv /path/jp_postal.csv --apply --backup-suffix 20261225

说明：截至 2026-12-25 已接入 VN_DIACHI_2026（30 脚本）与 JP_JAPANPOST_2026（39 脚本，KEN_ALL 专用解析）；
其它国家需先取得官方数据与许可并登记官方源，再用本脚本导入；仓库不内置未核实官方数据，避免污染真实数据。
"""
import argparse
import csv
import os
import re
import sys
import time
import unicodedata

import pymysql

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


def parse_csv(path):
    with open(path, "r", encoding="utf-8-sig", newline="") as f:
        reader = csv.DictReader(f)
        cols = {(c or "").strip() for c in (reader.fieldnames or [])}
        missing = {"postal_code", "city_name", "province_name"} - cols
        if missing:
            raise ValueError(f"CSV 缺少列: {sorted(missing)}；表头需含 postal_code,city_name,province_name")
        rows = []
        skip_empty = 0
        for x in reader:
            postal = (x.get("postal_code") or "").strip()
            city = (x.get("city_name") or "").strip()
            prov = (x.get("province_name") or "").strip()
            if not postal or not city or not norm_name(city):
                skip_empty += 1
                continue
            lat = x.get("latitude")
            lon = x.get("longitude")
            try:
                latv = float(lat) if lat not in (None, "") else None
                lonv = float(lon) if lon not in (None, "") else None
            except ValueError:
                latv = lonv = None
            sid = (x.get("source_id") or "").strip() or None
            rows.append((postal, city, norm_name(city), prov or None, norm_name(prov), latv, lonv, sid))
        return rows, skip_empty


def main():
    ap = argparse.ArgumentParser(description="官方邮编 CSV 导入（默认 dry-run）")
    ap.add_argument("--country", required=True, help="ISO2")
    ap.add_argument("--source-code", required=True, help="geo_postal_source.code（须 official=1）")
    ap.add_argument("--csv", required=True, help="官方 CSV 路径（UTF-8，表头见文件注释）")
    ap.add_argument("--apply", action="store_true", help="备份 + 替换同国同源 + 写库")
    ap.add_argument("--backup-suffix", default="20261225")
    ap.add_argument("--batch-size", type=int, default=2000)
    args = ap.parse_args()
    cc = args.country.strip().upper()
    src = args.source_code.strip()
    if len(cc) != 2:
        print("country 必须为 ISO2", file=sys.stderr)
        return 2
    if not os.path.exists(args.csv):
        print(f"CSV 不存在: {args.csv}", file=sys.stderr)
        return 2

    conn = connect()
    cur = conn.cursor()
    t0 = time.time()
    batch_id = None
    bak = f"geo_postal_official_bak_{args.backup_suffix}_{cc}"
    try:
        cur.execute(
            "SELECT official, enabled, country_code FROM geo_postal_source WHERE code=%s", (src,)
        )
        meta = cur.fetchone()
        if meta is None:
            print(f"[error] 未知来源 {src}：请先在 geo_postal_source 登记 official=1（V10 后 INSERT）", file=sys.stderr)
            return 2
        official, enabled, src_cc = int(meta[0]), int(meta[1]), meta[2]
        if official != 1 or enabled != 1:
            print(f"[error] 来源 {src} 不是启用的官方源（official={official}, enabled={enabled}）", file=sys.stderr)
            return 2
        if src_cc not in (cc, "*"):
            print(f"[error] 来源 {src} 适用国家={src_cc} 与 --country={cc} 不符", file=sys.stderr)
            return 2

        rows, skip_empty = parse_csv(args.csv)
        print(f"[parse] country={cc} source={src} rows={len(rows)} skip_empty={skip_empty} csv={args.csv}")
        if not rows:
            print("[error] 无有效行", file=sys.stderr)
            return 2
        unmatched_city = sum(1 for r in rows if not r[2])
        if unmatched_city:
            print(f"[warn] {unmatched_city} 行城市归一化为空（通常不应发生）")
        cur.execute("SELECT COUNT(*) FROM geo_postal_code WHERE source=%s AND country_code=%s", (src, cc))
        old_rows = int(cur.fetchone()[0])
        print(f"[plan] 将替换 {src}/{cc} 旧行 {old_rows} 行；写入新行 {len(rows)} 行（INSERT IGNORE 去重）")
        if not args.apply:
            print("[dry-run] 未写库；加 --apply 才会备份并导入")
            return 0

        batch_id = start_batch(
            job="postal_official_import", source=src, target=f"geo_postal_code[{cc}]",
            params={"country": cc, "csv": os.path.abspath(args.csv), "rows": len(rows),
                    "old_rows": old_rows, "backup": bak, "version": "GEO-004"},
        )
        cur.execute(f"CREATE TABLE IF NOT EXISTS `{bak}` AS "
                    "SELECT * FROM geo_postal_code WHERE source=%s AND country_code=%s", (src, cc))
        conn.commit()
        cur.execute(f"SELECT COUNT(*) FROM `{bak}`")
        bak_rows = int(cur.fetchone()[0])
        cur.execute("DELETE FROM geo_postal_code WHERE source=%s AND country_code=%s", (src, cc))
        sql = ("INSERT IGNORE INTO geo_postal_code "
               "(country_code, postal_code, city_name, city_name_norm, province_name, province_name_norm, "
               " latitude, longitude, source, source_id, status) "
               "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,1)")
        batch = []
        for r in rows:
            batch.append((cc, r[0], r[1], r[2], r[3], r[4], r[5], r[6], src, r[7]))
            if len(batch) >= args.batch_size:
                cur.executemany(sql, batch)
                batch.clear()
        if batch:
            cur.executemany(sql, batch)
        conn.commit()
        cur.execute("SELECT COUNT(*), SUM(postal_code=''), SUM(city_name_norm='') FROM geo_postal_code "
                    "WHERE source=%s AND country_code=%s", (src, cc))
        written, empty_p, empty_n = cur.fetchone()
        written = int(written or 0)
        cur.execute("SELECT COUNT(*) FROM geo_postal_code WHERE source=%s AND country_code=%s "
                    "AND province_region_id IS NOT NULL", (src, cc))
        prov_bound = int(cur.fetchone()[0])
        cur.execute("SELECT COUNT(*) FROM geo_postal_code WHERE source=%s AND country_code=%s "
                    "AND region_id IS NOT NULL", (src, cc))
        reg_bound = int(cur.fetchone()[0])
        finish_batch(batch_id, "SUCCESS", rows_read=len(rows), rows_written=written,
                     rows_skipped=max(len(rows) - written, 0) + skip_empty, rows_failed=0,
                     backup_ref=f"table={bak} ({bak_rows} rows)")
        print(f"[done] {src}/{cc}: written={written} (sent={len(rows)}, dup/ignored={len(rows) - written}), "
              f"old={old_rows}, backup={bak}({bak_rows}), empty_postal={empty_p}, empty_norm={empty_n}, "
              f"bound(region={reg_bound}, province={prov_bound}); batch={batch_id}; elapsed={time.time() - t0:.1f}s")
        print("[next] 运行 34_bind_postal_regions.py 绑定非 VN 节点；清缓存 platform:geo:postal:*")
        return 0
    except Exception as e:
        try:
            conn.rollback()
        except Exception:
            pass
        if batch_id:
            finish_batch(batch_id, "FAILED", error=str(e))
        print(f"[error] {e}", file=sys.stderr)
        return 2
    finally:
        conn.close()


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        sys.exit(130)
