#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
邮政编码导入脚本（GEO-003 / geo_postal_code）。

数据源：
  1) VN：Địa Chỉ Việt 越南行政区划公开数据（CC BY 4.0）
     https://github.com/HuyChuong/vietnam-administrative-units
     data/xa.csv（3,321 坊/社/特区，含 ma_buu_chinh 新邮编，依据 QĐ 2334/QĐ-BKHCN 2025）
     与 geo_region（VN L3）按 ma_xa == code 对齐；个别 code 版本差异按（省码 + 归一化名称）回退。
  2) 其他国家：GeoNames postal codes（CC BY 4.0）
     https://download.geonames.org/export/zip/allCountries.zip
     仅导入 geo_country 中启用的国家；VN 由官方数据覆盖，不导入 GeoNames VN（仅 14 条且旧）。
     按（国家 + 城市名）检索；不强行绑定 geo_region 节点（region_id 为空）。
     GeoNames fields: admin2（IN 县/ID 市·县）写入 admin2_name/admin2_norm；place_name 为邮局/乡镇/村。
     IN/ID 城市查询按 admin2 优先（见 44_backfill_postal_admin2.py 与 GeoPostalCodeMapper.xml）。

用法：
  python3 30_import_postal_codes.py                      # dry-run：只校验与统计，不写库
  python3 30_import_postal_codes.py --apply              # 全量导入（先删对应 source，再写入）
  python3 30_import_postal_codes.py --apply --only-vn    # 只导越南
  python3 30_import_postal_codes.py --apply --only-geonames --geonames-zip /tmp/postal/allCountries.zip

环境变量（默认与 scripts/geo 其他脚本一致）：
  MYSQL_HOST=127.0.0.1 MYSQL_PORT=3306 MYSQL_USER=platform MYSQL_PASSWORD=platform MYSQL_DB=platform
  POSTAL_WORK_DIR=/tmp/geo_postal_import   # 未显式给 --vn-csv / --geonames-zip 时的下载目录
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
from collections import Counter

import pymysql

from geo_batch import finish_batch, start_batch

VN_XA_URL = "https://raw.githubusercontent.com/HuyChuong/vietnam-administrative-units/main/data/xa.csv"
VN_TINH_URL = "https://raw.githubusercontent.com/HuyChuong/vietnam-administrative-units/main/data/tinh.csv"
GEONAMES_URL = "https://download.geonames.org/export/zip/allCountries.zip"
SOURCE_VN = "VN_DIACHI_2026"
SOURCE_GEONAMES = "GEONAMES"
BATCH_SIZE = 2000
GEONAMES_BATCH_SIZE = 5000

# GeoNames 批量写入期间临时摘除的二级索引，写完重建（1.7M 行可显著缩短导入时间）
_SECONDARY_INDEXES = {
    "idx_country_city": "ALTER TABLE geo_postal_code ADD INDEX idx_country_city (country_code, city_name_norm)",
    "idx_country_province": "ALTER TABLE geo_postal_code ADD INDEX idx_country_province (country_code, province_name_norm)",
    "idx_country_admin2": "ALTER TABLE geo_postal_code ADD INDEX idx_country_admin2 (country_code, admin2_norm)",
    "idx_country_postal": "ALTER TABLE geo_postal_code ADD INDEX idx_country_postal (country_code, postal_code)",
    "idx_region": "ALTER TABLE geo_postal_code ADD INDEX idx_region (region_id)",
    "idx_province_region": "ALTER TABLE geo_postal_code ADD INDEX idx_province_region (province_region_id)",
    "idx_source": "ALTER TABLE geo_postal_code ADD INDEX idx_source (source)",
}

# 与 Java 侧 PostalCodeNormalizer 保持同一规则（改一处必须同步另一处）
_SPECIAL = str.maketrans({
    "đ": "d", "ð": "d", "ø": "o", "ł": "l", "ß": "ss",
    "æ": "ae", "œ": "oe", "þ": "th",
})
_PREFIXES = (
    "thanh pho ", "tinh ", "phuong ", "xa ", "quan ",
    "huyen ", "thi tran ", "dac khu ", "tp ",
    "kota administrasi ", "kota adm. ", "kota ", "kabupaten ",
    "kecamatan ", "kelurahan ", "provinsi ",
)


def norm_name(name):
    """行政区/城市名归一化：小写、去音调、去标点空格、去一次行政前缀。"""
    if not name:
        return ""
    s = unicodedata.normalize("NFKC", str(name)).strip().lower().translate(_SPECIAL)
    s = unicodedata.normalize("NFD", s)
    s = "".join(ch for ch in s if unicodedata.category(ch) != "Mn")
    # 保留所有文字体系的字母/数字（韩文、俄文、日文等），仅把标点/空白归一为空格
    s = re.sub(r"[\W_]+", " ", s, flags=re.UNICODE).strip()
    for p in _PREFIXES:
        if s.startswith(p) and len(s) - len(p) >= 2:
            s = s[len(p):].strip()
            break
    return s.replace(" ", "")


def _connect():
    return pymysql.connect(
        host=os.environ.get("MYSQL_HOST", "127.0.0.1"),
        port=int(os.environ.get("MYSQL_PORT", "3306")),
        user=os.environ.get("MYSQL_USER", "platform"),
        password=os.environ.get("MYSQL_PASSWORD", "platform"),
        database=os.environ.get("MYSQL_DB", "platform"),
        charset="utf8mb4",
        autocommit=False,
    )


def _ensure_file(path, url):
    if path and os.path.exists(path) and os.path.getsize(path) > 0:
        return path
    work_dir = os.environ.get("POSTAL_WORK_DIR", "/tmp/geo_postal_import")
    os.makedirs(work_dir, exist_ok=True)
    target = path or os.path.join(work_dir, url.rsplit("/", 1)[-1])
    if os.path.exists(target) and os.path.getsize(target) > 0:
        return target
    print(f"[download] {url} -> {target}")
    req = urllib.request.Request(url, headers={"User-Agent": "platform-geo-postal-import/1.0"})
    with urllib.request.urlopen(req, timeout=180) as resp, open(target + ".part", "wb") as out:
        while True:
            chunk = resp.read(1024 * 256)
            if not chunk:
                break
            out.write(chunk)
    os.replace(target + ".part", target)
    return target


def _read_csv_rows(path):
    with open(path, "r", encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


def _float_or_none(v):
    try:
        if v is None or str(v).strip() == "":
            return None
        return float(v)
    except (TypeError, ValueError):
        return None


def _existing_indexes(cur):
    cur.execute(
        "SELECT DISTINCT index_name FROM information_schema.statistics "
        "WHERE table_schema=DATABASE() AND table_name='geo_postal_code'"
    )
    return {r[0] for r in cur.fetchall()}


def _drop_secondary_indexes(cur):
    existing = _existing_indexes(cur)
    for idx in _SECONDARY_INDEXES:
        if idx in existing:
            cur.execute(f"ALTER TABLE geo_postal_code DROP INDEX {idx}")
    print("[GEONAMES] secondary indexes dropped for bulk load")


def _ensure_secondary_indexes(cur):
    existing = _existing_indexes(cur)
    added = []
    for idx, ddl in _SECONDARY_INDEXES.items():
        if idx not in existing:
            cur.execute(ddl)
            added.append(idx)
    if added:
        print(f"[GEONAMES] secondary indexes rebuilt: {', '.join(added)}")


def load_vn(conn, xa_path, tinh_path, apply):
    """读取 VN 官方行政区划+邮编并与 geo_region VN L2/L3 对齐。"""
    xa_rows = _read_csv_rows(xa_path)
    tinh_rows = _read_csv_rows(tinh_path)
    cur = conn.cursor()
    cur.execute(
        "SELECT id, code, name, latitude, longitude, source_id "
        "FROM geo_region WHERE country_code='VN' AND level=3 AND status=1"
    )
    l3_rows = cur.fetchall()
    cur.execute("SELECT id, code, name FROM geo_region WHERE country_code='VN' AND level=2 AND status=1")
    l2_rows = cur.fetchall()

    l2_by_code = {(r[1] or "").strip(): r for r in l2_rows}
    l3_by_code = {(r[1] or "").strip(): r for r in l3_rows}
    l3_by_prov_name = {}
    for r in l3_rows:
        sid = (r[5] or "").strip()
        prov_code = sid.split("/", 1)[0] if "/" in sid else ""
        if prov_code:
            l3_by_prov_name[(prov_code, norm_name(r[2]))] = r

    tinh_codes = {(r.get("ma_tinh") or "").strip() for r in tinh_rows}
    missing_l2 = sorted(tinh_codes - set(l2_by_code))
    rows = []
    stat = Counter()
    unmatched = []
    covered_ids = set()
    for x in xa_rows:
        stat["source_rows"] += 1
        ma_xa = (x.get("ma_xa") or "").strip()
        ma_tinh = (x.get("ma_tinh") or "").strip()
        ten = (x.get("ten") or "").strip()
        postal = (x.get("ma_buu_chinh") or "").strip()
        if not postal:
            stat["missing_postal"] += 1
            continue
        node = l3_by_code.get(ma_xa)
        matched_by = "code"
        if node is None:
            node = l3_by_prov_name.get((ma_tinh, norm_name(ten)))
            matched_by = "name" if node is not None else "none"
        if node is None:
            stat["unmatched"] += 1
            unmatched.append((ma_xa, ten, ma_tinh, postal))
            continue
        stat["matched_" + matched_by] += 1
        covered_ids.add(node[0])
        l2 = l2_by_code.get(ma_tinh)
        province_name = l2[2] if l2 else (x.get("ten_tinh") or "").strip()
        city_name = node[2]
        rows.append((
            "VN", postal, city_name, norm_name(city_name),
            province_name or None, norm_name(province_name),
            node[0], l2[0] if l2 else None,
            node[3], node[4], SOURCE_VN, ma_xa,
        ))

    db_l3_without = [r for r in l3_rows if r[0] not in covered_ids]
    print(f"[VN] source rows={stat['source_rows']} matched_by_code={stat['matched_code']} "
          f"matched_by_name={stat['matched_name']} unmatched={stat['unmatched']} "
          f"missing_postal={stat['missing_postal']} db_l3_without_postal={len(db_l3_without)}")
    if missing_l2:
        print(f"[VN] WARN dataset province codes not in geo_region L2: {missing_l2}")
    if unmatched:
        print(f"[VN] unmatched sample: {unmatched[:5]}")
    if db_l3_without:
        print(f"[VN] L3 without postal sample: {[(r[0], r[1], r[2]) for r in db_l3_without[:8]]}")

    if apply:
        cur.execute("DELETE FROM geo_postal_code WHERE source=%s", (SOURCE_VN,))
        sql = (
            "INSERT IGNORE INTO geo_postal_code (country_code, postal_code, city_name, city_name_norm, "
            "province_name, province_name_norm, region_id, province_region_id, latitude, longitude, source, source_id) "
            "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)"
        )
        for i in range(0, len(rows), BATCH_SIZE):
            cur.executemany(sql, rows[i:i + BATCH_SIZE])
        conn.commit()
        cur.execute("SELECT COUNT(*) FROM geo_postal_code WHERE source=%s", (SOURCE_VN,))
        stat["inserted"] = int(cur.fetchone()[0])
        print(f"[VN] inserted rows in table: {stat['inserted']}")
    return rows, stat, len(db_l3_without)


def load_geonames(conn, zip_path, active_iso2, apply, limit=0):
    """流式读取 GeoNames allCountries.txt，按 geo_country 启用国家过滤（排除 VN）。"""
    cur = conn.cursor()
    if apply:
        cur.execute("DELETE FROM geo_postal_code WHERE source=%s", (SOURCE_GEONAMES,))
        conn.commit()
        _drop_secondary_indexes(cur)
        conn.commit()

    sql = (
        "INSERT IGNORE INTO geo_postal_code (country_code, postal_code, city_name, city_name_norm, "
        "province_name, province_name_norm, admin2_name, admin2_norm, "
        "region_id, province_region_id, latitude, longitude, source, source_id) "
        "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,NULL,NULL,%s,%s,%s,NULL)"
    )
    batch = []
    stat = Counter()
    per_country = Counter()
    sample = []
    started = time.time()

    try:
        with zipfile.ZipFile(zip_path) as zf:
            members = [n for n in zf.namelist() if n.endswith(".txt")]
            if not members:
                raise RuntimeError("GeoNames zip 内未找到 .txt")
            with zf.open(members[0]) as fh:
                text = io.TextIOWrapper(fh, encoding="utf-8", errors="replace")
                for line in text:
                    stat["source_rows"] += 1
                    parts = line.rstrip("\n").split("\t")
                    if len(parts) < 12:
                        stat["bad_line"] += 1
                        continue
                    cc = parts[0].strip().upper()
                    postal = parts[1].strip()
                    place = parts[2].strip() or parts[5].strip()
                    admin1 = parts[3].strip()
                    admin2 = parts[5].strip() if len(parts) > 5 else ""
                    if cc == "VN":
                        stat["skip_vn"] += 1
                        continue
                    if cc not in active_iso2:
                        stat["skip_not_in_geo_country"] += 1
                        continue
                    if not postal or not place:
                        stat["skip_empty"] += 1
                        continue
                    city_norm = norm_name(place)
                    if not city_norm:
                        stat["skip_empty"] += 1
                        continue
                    prov_norm = norm_name(admin1)
                    admin2_norm = norm_name(admin2)
                    row = (
                        cc, postal, place, city_norm, admin1 or None, prov_norm,
                        admin2 or None, admin2_norm or None,
                        _float_or_none(parts[9]), _float_or_none(parts[10]), SOURCE_GEONAMES,
                    )
                    stat["candidate"] += 1
                    per_country[cc] += 1
                    if len(sample) < 3:
                        sample.append((cc, postal, place, admin1, admin2, city_norm))
                    if limit and stat["candidate"] > limit:
                        break
                    if apply:
                        batch.append(row)
                        if len(batch) >= GEONAMES_BATCH_SIZE:
                            cur.executemany(sql, batch)
                            stat["sent"] += len(batch)
                            batch.clear()
    finally:
        if apply:
            if batch:
                cur.executemany(sql, batch)
                stat["sent"] += len(batch)
                batch.clear()
            conn.commit()
            _ensure_secondary_indexes(cur)
            conn.commit()

    if apply:
        cur.execute("SELECT COUNT(*) FROM geo_postal_code WHERE source=%s", (SOURCE_GEONAMES,))
        inserted = int(cur.fetchone()[0])
        stat["inserted"] = inserted
        print(f"[GEONAMES] inserted rows in table: {inserted} (sent={stat['sent']}, ignored_dupes={stat['sent'] - inserted})")

    print(f"[GEONAMES] source_rows={stat['source_rows']} candidate={stat['candidate']} "
          f"countries={len(per_country)} skip_vn={stat['skip_vn']} "
          f"skip_not_in_geo_country={stat['skip_not_in_geo_country']} skip_empty={stat['skip_empty']} "
          f"elapsed={time.time() - started:.1f}s")
    print(f"[GEONAMES] sample: {sample}")
    top = ", ".join(f"{cc}:{n}" for cc, n in per_country.most_common(10))
    print(f"[GEONAMES] top countries: {top}")
    return stat, per_country


def main():
    ap = argparse.ArgumentParser(description="导入邮政编码（VN 官方 + GeoNames）")
    ap.add_argument("--apply", action="store_true", help="写库；缺省 dry-run")
    ap.add_argument("--only-vn", action="store_true", help="只导 VN")
    ap.add_argument("--only-geonames", action="store_true", help="只导 GeoNames")
    ap.add_argument("--vn-csv", help="xa.csv 本地路径（缺省下载）")
    ap.add_argument("--vn-tinh-csv", help="tinh.csv 本地路径（缺省下载）")
    ap.add_argument("--geonames-zip", help="allCountries.zip 本地路径（缺省下载）")
    ap.add_argument("--geonames-limit", type=int, default=0, help="调试：GeoNames 最多导入 N 条（0=全部）")
    args = ap.parse_args()

    do_vn = not args.only_geonames
    do_geonames = not args.only_vn
    conn = _connect()
    batch_id = None
    vn_stat = {}
    geo_stat = {}
    try:
        if args.apply:
            batch_id = start_batch(
                job="postal_import",
                source="+".join([s for s, on in ((SOURCE_VN, do_vn), (SOURCE_GEONAMES, do_geonames)) if on]),
                target="geo_postal_code",
                params={"only_vn": args.only_vn, "only_geonames": args.only_geonames,
                        "geonames_limit": args.geonames_limit,
                        "full_refresh": bool(do_vn and do_geonames), "version": "GEO-003/004"},
            )
        if args.apply and do_vn and do_geonames:
            # 全量导入：TRUNCATE 瞬间清表，避免逐行 DELETE 1.6M+ 行耗时数分钟
            cur = conn.cursor()
            cur.execute("TRUNCATE TABLE geo_postal_code")
            conn.commit()
            print("[init] geo_postal_code truncated (full refresh)")
        if do_vn:
            xa_path = _ensure_file(args.vn_csv, VN_XA_URL)
            tinh_path = _ensure_file(args.vn_tinh_csv, VN_TINH_URL)
            _, vn_stat, _ = load_vn(conn, xa_path, tinh_path, args.apply)
        if do_geonames:
            zip_path = _ensure_file(args.geonames_zip, GEONAMES_URL)
            cur = conn.cursor()
            cur.execute("SELECT iso2 FROM geo_country WHERE status=1")
            active = {r[0].strip().upper() for r in cur.fetchall() if r[0]}
            geo_stat, _ = load_geonames(conn, zip_path, active, args.apply, args.geonames_limit)
        if args.apply:
            rows_read = int(vn_stat.get("source_rows", 0)) + int(geo_stat.get("source_rows", 0))
            rows_written = int(vn_stat.get("inserted", 0)) + int(geo_stat.get("inserted", 0))
            rows_skipped = int(geo_stat.get("candidate", 0)) - int(geo_stat.get("inserted", 0))
            rows_failed = int(vn_stat.get("unmatched", 0)) + int(geo_stat.get("skip_empty", 0))
            finish_batch(batch_id, "SUCCESS", rows_read=rows_read, rows_written=rows_written,
                         rows_skipped=max(rows_skipped, 0), rows_failed=rows_failed,
                         backup_ref="full refresh TRUNCATE (do_vn and do_geonames)" if (do_vn and do_geonames) else "source-scoped refresh")
        if not args.apply:
            print("dry-run 完成；加 --apply 才会写库。")
    except Exception as exc:
        if args.apply:
            finish_batch(batch_id, "FAILED", error=str(exc))
        raise
    finally:
        conn.close()


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        print("interrupted", file=sys.stderr)
        sys.exit(130)
