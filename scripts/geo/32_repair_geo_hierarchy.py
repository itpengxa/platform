#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
区划层级修复（GEO-004 / 数据治理）：
  1) VN L3 父级错挂修复：以 geo_region.source_id 的省级前缀（如 01/00091 → 01）为准，
     回挂到对应 L2（code=前缀）；与官方 xa.csv 的 ma_tinh 交叉校验（可选 --vn-csv）。
  2) 全表 path 重算：按 level=2→3→4→5 顺序，以 parent.path + id + '/' 重建（只修不一致行）。
     覆盖三类历史遗留：
       - VN L3 修复后，其 L4/L5 子树 path 跟随变化；
       - 14 国「L3 街道升级为 L4」后 L4 path 仍保留旧 L2 前缀（NO/RS/AE/AZ/JM/ME/IM/CV/MR/SZ/MK/ST/BW/TD 等）；
       - MG 3 条 L3 path 仍为 /1/... 旧国家前缀。
  只修改 `parent_id`（仅 VN L3）与 `path`（派生字段），不改 name/code/level/坐标/状态/邮编；
  apply 前自动落库备份表（已存在则跳过，不覆盖），并打印回滚 SQL。

用法：
  python3 32_repair_geo_hierarchy.py                 # dry-run：只核对与统计，不写库
  python3 32_repair_geo_hierarchy.py --apply         # 备份 + 事务修复 + 校验
  python3 32_repair_geo_hierarchy.py --apply --vn-csv /tmp/postal/xa.csv --vn-tinh-csv /tmp/postal/tinh.csv

环境变量同 scripts/geo/30_import_postal_codes.py（MYSQL_HOST/PORT/USER/PASSWORD/DB）。
"""
import argparse
import csv
import os
import sys
import time
import unicodedata

import pymysql

from geo_batch import finish_batch, start_batch

SUFFIX_DEFAULT = "20261225"
BAK_VN = "geo_region_vn_bak_{suffix}"
BAK_PATH = "geo_region_path_bak_{suffix}"


def norm_name(name):
    """与 PostalCodeNormalizer 同规则（仅用于 VN 名称回退校验）。"""
    special = str.maketrans({"đ": "d", "ð": "d", "ø": "o", "ł": "l", "ß": "ss",
                             "æ": "ae", "œ": "oe", "þ": "th"})
    prefixes = ("thanh pho ", "tinh ", "phuong ", "xa ", "quan ",
                "huyen ", "thi tran ", "dac khu ", "tp ")
    if not name:
        return ""
    s = unicodedata.normalize("NFKC", str(name)).strip().lower().translate(special)
    s = unicodedata.normalize("NFD", s)
    s = "".join(ch for ch in s if unicodedata.category(ch) != "Mn")
    import re
    s = re.sub(r"[\W_]+", " ", s, flags=re.UNICODE).strip()
    for p in prefixes:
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
    cur.execute(
        "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=%s",
        (name,),
    )
    return cur.fetchone()[0] > 0


def scalar(cur, sql, args=None):
    if args is None:
        cur.execute(sql)
    else:
        cur.execute(sql, args)
    row = cur.fetchone()
    return row[0] if row else None


def collect_state(cur):
    st = {}
    st["total"] = scalar(cur, "SELECT COUNT(*) FROM geo_region")
    st["vn_l3_wrong"] = scalar(
        cur,
        "SELECT COUNT(*) FROM geo_region r JOIN geo_region p ON p.id=r.parent_id "
        "WHERE r.country_code='VN' AND r.level=3 AND LEFT(r.source_id,2) <> p.code",
    )
    st["vn_l3_total"] = scalar(cur, "SELECT COUNT(*) FROM geo_region WHERE country_code='VN' AND level=3")
    st["vn_l3_no_split"] = scalar(
        cur, "SELECT COUNT(*) FROM geo_region WHERE country_code='VN' AND level=3 AND source_id NOT LIKE '%/%'"
    )
    st["vn_l3_orphan_l2"] = scalar(
        cur,
        "SELECT COUNT(*) FROM geo_region r WHERE r.country_code='VN' AND r.level=3 AND NOT EXISTS ("
        " SELECT 1 FROM geo_region p WHERE p.country_code='VN' AND p.level=2 AND p.code=LEFT(r.source_id,2))",
    )
    st["bad_path"] = scalar(
        cur,
        "SELECT COUNT(*) FROM geo_region r JOIN geo_region p ON p.id=r.parent_id "
        "WHERE r.level>=2 AND r.path <> CONCAT(p.path, r.id, '/')",
    )
    st["bad_path_by_level"] = {}
    cur.execute(
        "SELECT r.level, COUNT(*) FROM geo_region r JOIN geo_region p ON p.id=r.parent_id "
        "WHERE r.level>=2 AND r.path <> CONCAT(p.path, r.id, '/') GROUP BY r.level ORDER BY r.level"
    )
    for lvl, cnt in cur.fetchall():
        st["bad_path_by_level"][int(lvl)] = int(cnt)
    st["bad_parent_path"] = scalar(
        cur,
        "SELECT COUNT(*) FROM geo_region r JOIN geo_region p ON p.id=r.parent_id "
        "JOIN geo_region pp ON pp.id=p.parent_id "
        "WHERE r.level>=2 AND r.path <> CONCAT(p.path, r.id, '/') "
        "AND p.path <> CONCAT(pp.path, p.id, '/')",
    )
    st["orphans"] = scalar(
        cur, "SELECT COUNT(*) FROM geo_region r WHERE r.level>=2 AND NOT EXISTS (SELECT 1 FROM geo_region p WHERE p.id=r.parent_id)"
    )
    st["cross_country"] = scalar(
        cur,
        "SELECT COUNT(*) FROM geo_region r JOIN geo_region p ON p.id=r.parent_id "
        "WHERE r.level>=2 AND r.country_code <> p.country_code",
    )
    st["vn_by_level"] = {}
    cur.execute("SELECT level, COUNT(*) FROM geo_region WHERE country_code='VN' GROUP BY level ORDER BY level")
    for lvl, cnt in cur.fetchall():
        st["vn_by_level"][int(lvl)] = int(cnt)
    # 修复 VN L3 后会连带变化的 VN 后代数（L4 挂 L3 + L5 挂 L3）
    st["vn_desc_follow"] = scalar(
        cur,
        "SELECT COUNT(*) FROM geo_region r JOIN geo_region l3 ON l3.id=r.parent_id "
        "JOIN geo_region l2old ON l2old.id=l3.parent_id "
        "JOIN geo_region l2new ON l2new.country_code='VN' AND l2new.level=2 AND l2new.code=LEFT(l3.source_id,2) "
        "WHERE r.country_code='VN' AND r.level IN (4,5) AND l2new.id <> l3.parent_id",
    )
    return st


def check_official_vn(cur, xa_path, tinh_path):
    """用官方 xa.csv 交叉校验 VN L3 修复后的省份归属（按 code，缺失按省码+名称回退）。"""
    with open(xa_path, "r", encoding="utf-8-sig", newline="") as f:
        xa = list(csv.DictReader(f))
    cur.execute(
        "SELECT r.id, r.code, r.name, r.parent_id, l2.code FROM geo_region r "
        "JOIN geo_region l2 ON l2.id=r.parent_id WHERE r.country_code='VN' AND r.level=3"
    )
    rows = cur.fetchall()
    by_code = {r[1]: r for r in rows}
    by_key = {}
    for r in rows:
        by_key.setdefault((r[4], norm_name(r[2])), r)
    ok = 0
    bad = []
    unmatched = []
    for x in xa:
        ma_xa = (x.get("ma_xa") or "").strip()
        ma_tinh = (x.get("ma_tinh") or "").strip()
        ten = (x.get("ten") or "").strip()
        row = by_code.get(ma_xa) or by_key.get((ma_tinh, norm_name(ten)))
        if not row:
            unmatched.append((ma_xa, ten, ma_tinh))
            continue
        if row[4] == ma_tinh:
            ok += 1
        else:
            bad.append((ma_xa, ten, ma_tinh, row[4]))
    return {"total": len(xa), "ok": ok, "bad": len(bad), "unmatched": len(unmatched),
            "bad_sample": bad[:5], "unmatched_sample": unmatched[:5]}


def main():
    ap = argparse.ArgumentParser(description="修复 VN L3 父级错挂 + 全表 path 漂移（默认 dry-run）")
    ap.add_argument("--apply", action="store_true", help="落库备份 + 事务修复 + 校验")
    ap.add_argument("--backup-suffix", default=SUFFIX_DEFAULT, help="备份表后缀（默认 20261225）")
    ap.add_argument("--vn-csv", help="官方 xa.csv（可选，用于 VN 交叉校验）")
    ap.add_argument("--vn-tinh-csv", help="官方 tinh.csv（可选，仅检查文件存在）")
    args = ap.parse_args()

    bak_vn = BAK_VN.format(suffix=args.backup_suffix)
    bak_path = BAK_PATH.format(suffix=args.backup_suffix)
    conn = connect()
    cur = conn.cursor()
    t0 = time.time()
    try:
        before = collect_state(cur)
        print(f"[before] total={before['total']} vn_l3={before['vn_l3_total']} "
              f"vn_l3_wrong_parent={before['vn_l3_wrong']} vn_desc_follow={before['vn_desc_follow']}")
        print(f"[before] bad_path={before['bad_path']} by_level={before['bad_path_by_level']} "
              f"bad_parent_path={before['bad_parent_path']} orphans={before['orphans']} "
              f"cross_country={before['cross_country']}")
        print(f"[before] vn_by_level={before['vn_by_level']}")

        if before["vn_l3_no_split"] or before["vn_l3_orphan_l2"]:
            print("[WARN] VN L3 source_id 格式异常/无对应 L2：", before["vn_l3_no_split"], before["vn_l3_orphan_l2"])
        if before["bad_parent_path"]:
            print("[WARN] 存在父节点自身 path 也不一致的行，按层重算仍会逐级收敛（脚本按 2→5 顺序执行）")

        if args.vn_csv and args.vn_tinh_csv:
            if not (os.path.exists(args.vn_csv) and os.path.exists(args.vn_tinh_csv)):
                print("[WARN] 官方 csv 路径不存在，跳过交叉校验")
                args.vn_csv = None
        if args.vn_csv:
            pre = check_official_vn(cur, args.vn_csv, args.vn_tinh_csv)
            print(f"[before][official] vn ok={pre['ok']}/{pre['total']} bad={pre['bad']} unmatched={pre['unmatched']}")

        if not args.apply:
            print("dry-run 完成；加 --apply 才会备份并写库。")
            return

        # --- 备份（幂等：已存在则保留，不覆盖） ---
        cur.execute(f"CREATE TABLE IF NOT EXISTS {bak_vn} AS SELECT * FROM geo_region WHERE country_code='VN'")
        conn.commit()
        n_vn_bak = scalar(cur, f"SELECT COUNT(*) FROM {bak_vn}")
        print(f"[backup] {bak_vn}: {n_vn_bak} rows")
        cur.execute(
            f"CREATE TABLE IF NOT EXISTS {bak_path} AS "
            "SELECT r.* FROM geo_region r JOIN geo_region p ON p.id=r.parent_id "
            "WHERE r.level>=2 AND r.path <> CONCAT(p.path, r.id, '/')"
        )
        conn.commit()
        n_path_bak = scalar(cur, f"SELECT COUNT(*) FROM {bak_path}")
        print(f"[backup] {bak_path}: {n_path_bak} rows (path 异常行；VN 全量见 {bak_vn})")
        batch_id = start_batch(
            job="hierarchy_repair", source="geo_region(source_id / official xa.csv)",
            target="geo_region.parent_id,path",
            params={"backup_vn": bak_vn, "backup_path": bak_path, "vn_csv": args.vn_csv,
                    "version": "GEO-004"},
        )

        # --- 事务修复 ---
        cur.execute("START TRANSACTION")
        cur.execute(
            "UPDATE geo_region r JOIN geo_region p ON p.country_code='VN' AND p.level=2 "
            "AND p.code = LEFT(r.source_id, 2) "
            "SET r.parent_id = p.id, r.path = CONCAT(p.path, r.id, '/') "
            "WHERE r.country_code='VN' AND r.level=3 AND r.source_id LIKE '%/%' "
            "AND (r.parent_id <> p.id OR r.path <> CONCAT(p.path, r.id, '/'))"
        )
        n_vn = cur.rowcount
        print(f"[fix] VN L3 re-parent/path updated: {n_vn}")
        path_updated = {}
        for lvl in (2, 3, 4, 5):
            cur.execute(
                "UPDATE geo_region r JOIN geo_region p ON p.id=r.parent_id "
                "SET r.path = CONCAT(p.path, r.id, '/') "
                "WHERE r.level=%s AND r.path <> CONCAT(p.path, r.id, '/')",
                (lvl,),
            )
            path_updated[lvl] = cur.rowcount
        print(f"[fix] path rebuilt by level: {path_updated}")
        conn.commit()

        # --- 校验 ---
        after = collect_state(cur)
        print(f"[after] total={after['total']} vn_l3_wrong_parent={after['vn_l3_wrong']} "
              f"bad_path={after['bad_path']} bad_parent_path={after['bad_parent_path']} "
              f"orphans={after['orphans']} cross_country={after['cross_country']} "
              f"vn_by_level={after['vn_by_level']}")
        # 非层级字段未变（VN 全量比对 + 非 VN 仅 path 变化）
        unchanged_vn = scalar(
            cur,
            f"SELECT COUNT(*) FROM {bak_vn} b JOIN geo_region r ON r.id=b.id "
            "WHERE NOT (r.name <=> b.name AND r.name_en <=> b.name_en AND r.name_ch <=> b.name_ch "
            "AND r.code <=> b.code AND r.level <=> b.level AND r.country_code <=> b.country_code "
            "AND r.region_type <=> b.region_type AND r.is_leaf <=> b.is_leaf "
            "AND r.latitude <=> b.latitude AND r.longitude <=> b.longitude "
            "AND r.source <=> b.source AND r.source_id <=> b.source_id AND r.status <=> b.status)",
        )
        unchanged_path = scalar(
            cur,
            f"SELECT COUNT(*) FROM {bak_path} b JOIN geo_region r ON r.id=b.id "
            "WHERE NOT (r.parent_id <=> b.parent_id AND r.name <=> b.name AND r.code <=> b.code "
            "AND r.level <=> b.level AND r.country_code <=> b.country_code AND r.status <=> b.status)",
        )
        print(f"[verify] VN non-hierarchy fields changed={unchanged_vn}; "
              f"non-VN path-backup non-path fields changed={unchanged_path}")
        official_after = None
        if args.vn_csv:
            official_after = check_official_vn(cur, args.vn_csv, args.vn_tinh_csv)
            print(f"[verify][official] vn ok={official_after['ok']}/{official_after['total']} "
                  f"bad={official_after['bad']} unmatched={official_after['unmatched']}")

        ok = (
            after["vn_l3_wrong"] == 0
            and after["bad_path"] == 0
            and after["orphans"] == 0
            and after["cross_country"] == 0
            and after["total"] == before["total"]
            and after["vn_by_level"] == before["vn_by_level"]
            and unchanged_vn == 0
            and unchanged_path == 0
            and (official_after is None or (official_after["bad"] == 0 and official_after["unmatched"] == 0))
        )
        print(f"[result] {'PASS' if ok else 'FAIL'} elapsed={time.time() - t0:.1f}s")
        print("[rollback SQL]")
        print(f"  START TRANSACTION;")
        print(f"  UPDATE geo_region r JOIN {bak_vn} b ON b.id=r.id SET r.parent_id=b.parent_id, r.path=b.path;")
        print(f"  UPDATE geo_region r JOIN {bak_path} b ON b.id=r.id SET r.path=b.path;")
        print(f"  COMMIT;")
        finish_batch(
            batch_id, "SUCCESS" if ok else "FAILED",
            rows_read=int(before["vn_l3_total"]),
            rows_written=int(n_vn + sum(path_updated.values())),
            rows_skipped=0,
            rows_failed=0 if ok else 1,
            backup_ref=f"tables={bak_vn}({n_vn_bak}),{bak_path}({n_path_bak})",
            error=None if ok else "post-fix verification failed",
        )
        if not ok:
            sys.exit(2)
    except Exception:
        try:
            conn.rollback()
        except Exception:
            pass
        raise
    finally:
        conn.close()


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        print("interrupted", file=sys.stderr)
        sys.exit(130)
