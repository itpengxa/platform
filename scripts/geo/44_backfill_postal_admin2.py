#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
回填 GeoNames 邮编二级行政区 admin2（IN/ID 城市·县匹配，2026-12-25）。

背景：GeoNames place_name 在印度是邮局/地方名（New Delhi G.P.O./Mumbai G.P.O.），在印尼是
kelurahan/村（Gambir/Braga/Kesawan），而城市/县在 admin2（IN: New Delhi/Mumbai/Bengaluru；
ID: Kota Bandung/Kota Denpasar/Kota Administrasi Jakarta Selatan）。仅按 place_name 检索时
"Denpasar" 无结果、"Bandung" 先命中外省同名村。本脚本从 GeoNames 原始 allCountries 回填
geo_postal_code.admin2_name / admin2_norm（V13 列），并把 ID 的 province_name_norm 按新规则
去 "Provinsi " 前缀；配合 GeoPostalCodeMapper.searchByCity 的 IN/ID admin2 优先排序。

数据源：GeoNames allCountries（CC BY 4.0，dump 2026-12-24；本地 /tmp/postal/allCountries.txt
或 .zip；与 scripts/geo/30_import_postal_codes.py 相同）。
只更新 IN/ID；不改 postal_code/city_name/province_name/region_id；可回滚（备份表）。

用法：
  /usr/bin/python3 scripts/geo/44_backfill_postal_admin2.py                      # dry-run
  /usr/bin/python3 scripts/geo/44_backfill_postal_admin2.py --apply --backup-suffix 20261225
  /usr/bin/python3 scripts/geo/44_backfill_postal_admin2.py --rollback --backup-suffix 20261225
"""
import argparse
import collections
import os
import re
import sys
import time
import unicodedata
import zipfile

import pymysql

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from geo_batch import start_batch, finish_batch  # noqa: E402

DEFAULT_SUFFIX = "20261225"
DEFAULT_COUNTRIES = "IN,ID"
RAW_CANDIDATES = [
    "/tmp/postal/allCountries.txt",
    "/tmp/postal/allCountries.zip",
    "/tmp/geo_postal_import/allCountries.txt",
    "/tmp/geo_postal_import/allCountries.zip",
]
# 与 30_import_postal_codes.py / Java PostalCodeNormalizer 保持一致（改一处同步两处）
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
    if not name:
        return ""
    s = unicodedata.normalize("NFKC", str(name)).strip().lower().translate(_SPECIAL)
    s = unicodedata.normalize("NFD", s)
    s = "".join(ch for ch in s if unicodedata.category(ch) != "Mn")
    s = re.sub(r"[\W_]+", " ", s, flags=re.UNICODE).strip()
    for p in _PREFIXES:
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


def table_exists(cur, name):
    cur.execute("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=%s", (name,))
    return cur.fetchone()[0] > 0


def find_raw(explicit):
    if explicit:
        if not os.path.exists(explicit):
            raise SystemExit(f"raw GeoNames 文件不存在: {explicit}")
        return explicit
    for p in RAW_CANDIDATES:
        if os.path.exists(p) and os.path.getsize(p) > 0:
            return p
    raise SystemExit(
        "未找到 GeoNames allCountries（可用 --raw 指定 /tmp/postal/allCountries.txt 或 .zip）；"
        "下载：https://download.geonames.org/export/zip/allCountries.zip（CC BY 4.0）")


def iter_raw(raw_path, countries):
    """流式读取 GeoNames allCountries.txt / .zip，仅产出目标国家行。"""
    def lines():
        if raw_path.endswith(".zip"):
            with zipfile.ZipFile(raw_path) as zf:
                member = next((n for n in zf.namelist() if n.endswith(".txt")), None)
                if not member:
                    raise SystemExit("zip 中未找到 .txt")
                with zf.open(member) as fh:
                    for b in fh:
                        yield b.decode("utf-8", "replace")
        else:
            with open(raw_path, "r", encoding="utf-8", errors="replace") as fh:
                yield from fh
    for line in lines():
        p = line.rstrip("\n").split("\t")
        if len(p) < 8:
            continue
        cc = p[0].strip().upper()
        if cc in countries:
            yield p


def load_mapping(raw_path, countries, cur):
    """(cc, postal, city_norm) → (admin2_name, admin2_norm)，按原始行出现频次取众数。"""
    cnt = collections.defaultdict(collections.Counter)
    raw_rows = 0
    for p in iter_raw(raw_path, countries):
        raw_rows += 1
        cc, postal, place, admin2 = p[0].strip().upper(), p[1].strip(), p[2].strip(), p[5].strip()
        if not postal or not place or not admin2:
            continue
        cnorm = norm_name(place)
        a2norm = norm_name(admin2)
        if not cnorm or not a2norm:
            continue
        cnt[(cc, postal, cnorm)][(admin2[:255], a2norm[:255])] += 1
    mapping = {}
    conflicts = 0
    for k, c in cnt.items():
        if len(c) > 1:
            conflicts += 1
        mapping[k] = c.most_common(1)[0][0]
    # DB 侧命中统计
    db_rows = 0
    matched = 0
    cur.execute("SELECT country_code, postal_code, city_name_norm FROM geo_postal_code WHERE country_code IN (%s)"
                % ",".join(["%s"] * len(countries)), tuple(sorted(countries)))
    for cc, postal, cnorm in cur.fetchall():
        db_rows += 1
        if (cc, postal, cnorm) in mapping:
            matched += 1
    return mapping, {"raw_rows": raw_rows, "countries": {c: 0 for c in countries},
                     "mapping_keys": len(mapping), "conflicts": conflicts,
                     "db_rows": db_rows, "matched": matched}


def backup_name(suffix):
    return f"geo_postal_code_admin2_bak_{suffix}"


def planned_id_province_norms(cur):
    cur.execute("SELECT DISTINCT province_name, province_name_norm FROM geo_postal_code WHERE country_code='ID'")
    out = []
    for name, old in cur.fetchall():
        new = norm_name(name) if name else ""
        if new != (old or ""):
            out.append((name, old, new))
    return out


def apply_backfill(args):
    raw = find_raw(args.raw)
    countries = [c.strip().upper() for c in args.countries.split(",") if c.strip()]
    conn = connect()
    cur = conn.cursor()
    started = time.time()
    if not table_exists(cur, "geo_postal_code"):
        raise SystemExit("缺少 geo_postal_code")
    cur.execute("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() "
                "AND table_name='geo_postal_code' AND column_name='admin2_norm'")
    if cur.fetchone()[0] != 1:
        raise SystemExit("缺少 admin2_name/admin2_norm 列；请先启动应用执行 Flyway V13（或 sql/geo_postal_admin2_013.sql）")
    mapping, stat = load_mapping(raw, countries, cur)
    prov_plan = planned_id_province_norms(cur)
    print(f"[plan] raw={raw} countries={countries} raw_rows={stat['raw_rows']:,} "
          f"mapping_keys={stat['mapping_keys']:,} conflicts={stat['conflicts']} "
          f"db_rows={stat['db_rows']:,} matched={stat['matched']:,} "
          f"id_province_norm_updates={len(prov_plan)}", flush=True)
    for c in countries:
        q = ("SELECT admin2_norm, COUNT(*) FROM geo_postal_code p "
             "WHERE p.country_code=%s AND p.city_name_norm IN (SELECT city_name_norm FROM geo_postal_code WHERE country_code=%s)")
        # 简单样例（实际命中由 mapping 决定，dry-run 不做全量 join）
        cur.execute("SELECT postal_code, city_name, city_name_norm FROM geo_postal_code WHERE country_code=%s LIMIT 3", (c,))
        print(f"  {c} sample rows: {[(r[0], r[1]) for r in cur.fetchall()]}")
    # dry-run 模拟命中
    cur.execute("SELECT id, country_code, postal_code, city_name_norm FROM geo_postal_code WHERE country_code IN (%s)"
                % ",".join(["%s"] * len(countries)), tuple(sorted(countries)))
    will_rows = [(r[0], *mapping[(r[1], r[2], r[3])]) for r in cur.fetchall() if (r[1], r[2], r[3]) in mapping]
    print(f"[plan] 将回填 admin2 行数={len(will_rows):,}；ID province_name_norm 更新={len(prov_plan)} 组", flush=True)
    samples = []
    for cc, a2 in (("IN", "mumbai"), ("IN", "newdelhi"), ("ID", "denpasar"), ("ID", "bandung"), ("ID", "jakarta")):
        cur.execute("SELECT COUNT(*), MIN(postal_code), MAX(postal_code) FROM geo_postal_code WHERE country_code=%s AND admin2_norm=%s", (cc, a2))
        samples.append((cc, a2, cur.fetchone()))
    print(f"[dry-run] 当前 admin2 样例统计（未写入）: {samples}", flush=True)
    if not args.apply:
        print(f"[dry-run] 未写库；约 {len(will_rows):,} 行 admin2 + {len(prov_plan)} 组省 norm（{time.time()-started:.1f}s）", flush=True)
        return 0

    bak = backup_name(args.backup_suffix)
    if table_exists(cur, bak):
        raise SystemExit(f"备份表 {bak} 已存在；请换 --backup-suffix 或先 --rollback/清理")
    batch_id = start_batch("postal_admin2_backfill", source="GEONAMES", target="geo_postal_code",
                           operator="cli", params={"countries": countries, "raw": raw,
                                                   "backup": bak, "suffix": args.backup_suffix})
    try:
        cur.execute(f"CREATE TABLE {bak} AS SELECT id, admin2_name, admin2_norm, province_name_norm "
                    "FROM geo_postal_code WHERE country_code IN (%s)" % ",".join(["%s"] * len(countries)),
                    tuple(sorted(countries)))
        cur.execute(f"ALTER TABLE {bak} ADD PRIMARY KEY (id)")
        print(f"[backup] {bak}: {cur.rowcount if cur.rowcount > 0 else 'created'}", flush=True)
        cur.execute("CREATE TEMPORARY TABLE tmp_admin2 (country_code CHAR(2) NOT NULL, postal_code VARCHAR(16) NOT NULL, "
                    "city_name_norm VARCHAR(128) NOT NULL, admin2_name VARCHAR(255) NOT NULL, admin2_norm VARCHAR(255) NOT NULL, "
                    "PRIMARY KEY (country_code, postal_code, city_name_norm)) ENGINE=InnoDB")
        vals = [(k[0], k[1], k[2], v[0], v[1]) for k, v in mapping.items()]
        for i in range(0, len(vals), 2000):
            cur.executemany("INSERT INTO tmp_admin2 VALUES (%s,%s,%s,%s,%s)", vals[i:i + 2000])
        cur.execute("UPDATE geo_postal_code p JOIN tmp_admin2 t ON t.country_code=p.country_code "
                    "AND t.postal_code=p.postal_code AND t.city_name_norm=p.city_name_norm "
                    "SET p.admin2_name=t.admin2_name, p.admin2_norm=t.admin2_norm "
                    "WHERE p.country_code IN (%s)" % ",".join(["%s"] * len(countries)), tuple(sorted(countries)))
        updated = cur.rowcount
        prov_updates = 0
        for name, old, new in prov_plan:
            cur.execute("UPDATE geo_postal_code SET province_name_norm=%s WHERE country_code='ID' AND province_name=%s AND province_name_norm=%s",
                        (new, name, old or ""))
            prov_updates += cur.rowcount
        cur.execute("DROP TEMPORARY TABLE tmp_admin2")
        # 校验
        cur.execute("SELECT country_code, COUNT(*), SUM(admin2_norm IS NOT NULL) FROM geo_postal_code WHERE country_code IN (%s) GROUP BY country_code"
                    % ",".join(["%s"] * len(countries)), tuple(sorted(countries)))
        after = {r[0]: (r[1], int(r[2] or 0)) for r in cur.fetchall()}
        for cc in countries:
            if after.get(cc, (0, 0))[1] == 0:
                raise RuntimeError(f"{cc} admin2 回填校验失败（0 行）")
        cur.execute("SELECT COUNT(*) FROM geo_postal_code WHERE country_code IN (%s) AND admin2_norm IS NOT NULL AND admin2_norm=''"
                    % ",".join(["%s"] * len(countries)), tuple(sorted(countries)))
        if cur.fetchone()[0] != 0:
            raise RuntimeError("存在空 admin2_norm")
        conn.commit()
        checks = []
        for cc, a2 in (("IN", "mumbai"), ("IN", "newdelhi"), ("ID", "denpasar"), ("ID", "bandung"), ("ID", "jakarta")):
            cur.execute("SELECT COUNT(*), MIN(postal_code), MAX(postal_code) FROM geo_postal_code WHERE country_code=%s AND admin2_norm=%s", (cc, a2))
            checks.append((cc, a2, cur.fetchone()))
        finish_batch(batch_id, "SUCCESS", rows_read=stat["raw_rows"], rows_written=updated,
                     backup_ref=f"{bak}({stat['db_rows']})")
        print(f"[apply] admin2 更新={updated:,} 行；ID province_norm 更新={prov_updates:,} 行；"
              f"匹配率={stat['matched']}/{stat['db_rows']}；after={after}；batch={batch_id}；{time.time()-started:.1f}s", flush=True)
        print(f"[verify] admin2 样例: {checks}", flush=True)
        print(f"[rollback] 停应用或清缓存后可执行：\n  /usr/bin/python3 scripts/geo/44_backfill_postal_admin2.py --rollback --backup-suffix {args.backup_suffix}\n  清 Redis platform:geo:postal:*（或全部 platform:geo:*）", flush=True)
        return 0
    except Exception:
        conn.rollback()
        finish_batch(batch_id, "FAILED", rows_read=stat["raw_rows"], error=repr(sys.exc_info()[1]))
        raise
    finally:
        conn.close()


def rollback(args):
    bak = backup_name(args.backup_suffix)
    conn = connect()
    cur = conn.cursor()
    started = time.time()
    if not table_exists(cur, bak):
        raise SystemExit(f"备份表不存在: {bak}")
    batch_id = start_batch("postal_admin2_rollback", source="GEONAMES", target="geo_postal_code",
                           operator="cli", params={"backup": bak, "suffix": args.backup_suffix})
    try:
        cur.execute(f"SELECT COUNT(*) FROM {bak}")
        n = cur.fetchone()[0]
        cur.execute(f"UPDATE geo_postal_code p JOIN {bak} b ON b.id=p.id "
                    "SET p.admin2_name=b.admin2_name, p.admin2_norm=b.admin2_norm, p.province_name_norm=b.province_name_norm")
        restored = cur.rowcount
        conn.commit()
        finish_batch(batch_id, "SUCCESS", rows_read=n, rows_written=restored, backup_ref=bak)
        print(f"[rollback] 自 {bak} 恢复 {restored:,} 行（备份 {n:,}）；batch={batch_id}；{time.time()-started:.1f}s", flush=True)
        print("[next] 清 Redis platform:geo:*，重启/继续使用", flush=True)
        return 0
    except Exception:
        conn.rollback()
        finish_batch(batch_id, "FAILED", error=repr(sys.exc_info()[1]))
        raise
    finally:
        conn.close()


def main():
    ap = argparse.ArgumentParser(description="回填 GeoNames 邮编 admin2（IN/ID）")
    ap.add_argument("--apply", action="store_true", help="写库（缺省 dry-run）")
    ap.add_argument("--rollback", action="store_true", help="从备份表回滚")
    ap.add_argument("--backup-suffix", default=DEFAULT_SUFFIX, help=f"备份表后缀（默认 {DEFAULT_SUFFIX}）")
    ap.add_argument("--countries", default=DEFAULT_COUNTRIES, help="国家码（默认 IN,ID）")
    ap.add_argument("--raw", help="GeoNames allCountries.txt / .zip 路径")
    args = ap.parse_args()
    if args.rollback:
        return rollback(args)
    return apply_backfill(args)


if __name__ == "__main__":
    sys.exit(main())
