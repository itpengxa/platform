#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
修复法国（FR）L3 省（département）→ L2 大区（région）层级错挂（2026-12-25）。

问题（测试欧洲反查时发现）：
  FR geo_region L3 101 个 département 中 61 个 parent_id 错挂（部分挂到 Aude/Paris/Eure 等其他 L3，
  形成 L3→L3 甚至多级链）；典型：Paris 挂在 Aude 下 → 路径 法国/Occitanie/Aude/Paris，
  导致反查 Paris 归到 Aude、L4 巴黎公社与巴黎邮编/区划路径全错。
  L4 34,875 个 commune 的 parent_id 本身正确（按 INSEE 省码挂到对应 L3），仅路径随 L3 错挂；
  本脚本按 INSEE 官方「省码→大区码」映射重建 101 个 L3 的 parent_id，并重建 L3/L4 path；
  同时校验 L4 与 L3 的省码一致（异常则中止）。

备份/回滚：geo_region_fr_bak_<suffix>（L3+L4 id,parent_id,path，34,976 行）；
  回滚仅恢复 FR L3/L4 的 parent_id/path；不改 L1/L2 与其他国家；批次台账 geo_import_batch。

用法：
  /usr/bin/python3 scripts/geo/45_repair_fr_hierarchy.py                       # dry-run
  /usr/bin/python3 scripts/geo/45_repair_fr_hierarchy.py --apply --backup-suffix 20261225
  /usr/bin/python3 scripts/geo/45_repair_fr_hierarchy.py --rollback --backup-suffix 20261225
"""
import argparse
import collections
import os
import sys
import time

import pymysql

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from geo_batch import start_batch, finish_batch  # noqa: E402

DEFAULT_SUFFIX = "20261225"

# INSEE 官方大区码 → 省码（metro + 5 海外省；CORSE 2A/2B）
REGION_DEPTS = {
    "01": ["971"], "02": ["972"], "03": ["973"], "04": ["974"], "06": ["976"],
    "11": ["75", "77", "78", "91", "92", "93", "94", "95"],
    "24": ["18", "28", "36", "37", "41", "45"],
    "27": ["21", "25", "39", "58", "70", "71", "89", "90"],
    "28": ["14", "27", "50", "61", "76"],
    "32": ["02", "59", "60", "62", "80"],
    "44": ["08", "10", "51", "52", "54", "55", "57", "67", "68", "88"],
    "52": ["44", "49", "53", "72", "85"],
    "53": ["22", "29", "35", "56"],
    "75": ["16", "17", "19", "23", "24", "33", "40", "47", "64", "79", "86", "87"],
    "76": ["09", "11", "12", "30", "31", "32", "34", "46", "48", "65", "66", "81", "82"],
    "84": ["01", "03", "07", "15", "26", "38", "42", "43", "63", "69", "73", "74"],
    "93": ["04", "05", "06", "13", "83", "84"],
    "94": ["2A", "2B"],
}
DEPT_TO_REGION = {d: r for r, ds in REGION_DEPTS.items() for d in ds}


def connect():
    return pymysql.connect(
        host=os.environ.get("MYSQL_HOST", "127.0.0.1"), port=int(os.environ.get("MYSQL_PORT", "3306")),
        user=os.environ.get("MYSQL_USER", "platform"), password=os.environ.get("MYSQL_PASSWORD", "platform"),
        database=os.environ.get("MYSQL_DB", "platform"), charset="utf8mb4", autocommit=False,
    )


def table_exists(cur, name):
    cur.execute("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=%s", (name,))
    return cur.fetchone()[0] > 0


def backup_name(suffix):
    return f"geo_region_fr_bak_{suffix}"


def dept_of_commune(source_id):
    """INSEE commune code → département code（2A/2B; 97x 海外; 其他前 2 位）。"""
    if not source_id:
        return None
    s = source_id.strip()
    if s[:2] in ("2A", "2B"):
        return s[:2]
    if s[:2] == "97":
        return s[:3]
    return s[:2]


def load_plan(cur):
    cur.execute("SELECT id, parent_id, path FROM geo_region WHERE country_code='FR' AND level=2 AND status=1")
    regions = {r[0]: {"id": r[0], "parent": r[1], "path": r[2]} for r in cur.fetchall()}
    cur.execute("SELECT id, parent_id, path FROM geo_region WHERE country_code='FR' AND level=1 AND status=1")
    root = cur.fetchone()
    if root is None:
        raise SystemExit("FR L1 节点不存在")
    cur.execute("SELECT id, name, source_id, parent_id, path FROM geo_region WHERE country_code='FR' AND level=2 AND status=1")
    regions_by_code = {}
    bad_regions = []
    for rid, name, code, pid, path in cur.fetchall():
        if code not in REGION_DEPTS:
            bad_regions.append((rid, name, code))
            continue
        regions_by_code[code] = {"id": rid, "name": name, "path": path}
    if bad_regions:
        raise SystemExit(f"FR L2 大区码不在 INSEE 映射: {bad_regions}")
    cur.execute("SELECT id, name, source_id, parent_id, path FROM geo_region WHERE country_code='FR' AND level=3 AND status=1")
    depts = []
    for did, name, code, pid, path in cur.fetchall():
        if code not in DEPT_TO_REGION:
            raise SystemExit(f"FR L3 省码未知: id={did} name={name} code={code}")
        rcode = DEPT_TO_REGION[code]
        reg = regions_by_code.get(rcode)
        if reg is None:
            raise SystemExit(f"FR L3 {name}({code}) 对应大区 {rcode} 缺失")
        depts.append({"id": did, "name": name, "code": code, "old_parent": pid, "old_path": path,
                      "new_parent": reg["id"], "new_path": reg["path"] + f"{did}/",
                      "region_code": rcode})
    if len(depts) != 101:
        raise SystemExit(f"FR L3 数量 {len(depts)} != 101")
    l3_by_code = {d["code"]: d for d in depts}
    cur.execute("SELECT id, name, source_id, parent_id, path FROM geo_region WHERE country_code='FR' AND level=4 AND status=1")
    communes = []
    bad_communes = []
    for cid, name, code, pid, path in cur.fetchall():
        dc = dept_of_commune(code)
        l3 = l3_by_code.get(dc)
        if l3 is None or pid != l3["id"]:
            bad_communes.append((cid, name, code, pid, dc))
            continue
        communes.append({"id": cid, "name": name, "code": code, "parent": pid,
                         "old_path": path, "new_path": l3["new_path"] + f"{cid}/"})
    if bad_communes:
        raise SystemExit(f"FR L4 公社父级/省码不一致 {len(bad_communes)} 行，样本 {bad_communes[:5]}；中止")
    cur.execute("SELECT COUNT(*) FROM geo_region WHERE country_code='FR' AND level>=5 AND status=1")
    deeper = cur.fetchone()[0]
    if deeper:
        raise SystemExit(f"FR 存在 L5+ 节点 {deeper} 行，本脚本未覆盖；中止")
    return root, regions_by_code, depts, communes


def apply_repair(args):
    conn = connect()
    cur = conn.cursor()
    started = time.time()
    root, regions, depts, communes = load_plan(cur)
    changed_l3 = [d for d in depts if d["old_parent"] != d["new_parent"] or d["old_path"] != d["new_path"]]
    changed_l4 = [c for c in communes if c["old_path"] != c["new_path"]]
    l3_code_by_id = {d["id"]: d["code"] for d in depts}
    l4_code_by_id = {c["id"]: c["code"] for c in communes}
    print(f"[plan] FR L1 root={root[0]}（{root[2]}）；L2 大区={len(regions)}；L3 省={len(depts)}；L4 公社={len(communes):,}", flush=True)
    print(f"[plan] 需修复 L3 parent/path={len(changed_l3)}；L4 path={len(changed_l4):,}", flush=True)
    for name in ("Paris", "Lyon", "Marseille", "Bordeaux", "Lille", "Toulouse", "Nantes"):
        d = next((x for x in depts if x["name"] == name), None)
        if d:
            print(f"  {name}: L2 {d['old_parent']} -> {d['new_parent']} | {d['old_path']} -> {d['new_path']}", flush=True)
    fixed_l3 = [d for d in depts if d["old_parent"] != d["new_parent"]]
    print(f"[plan] L3 父级错挂={len(fixed_l3)}（其余仅重建 path）；L4 仅重建 path", flush=True)
    if not args.apply:
        print(f"[dry-run] 未写库（{time.time()-started:.1f}s）；--apply 将写备份 + 事务重建", flush=True)
        return 0

    bak = backup_name(args.backup_suffix)
    if table_exists(cur, bak):
        raise SystemExit(f"备份表 {bak} 已存在；请换 --backup-suffix 或先回滚/清理")
    batch_id = start_batch("fr_hierarchy_repair", source="FR_INSEE_REPAIR_2026", target="geo_region",
                           operator="cli", params={"backup": bak, "suffix": args.backup_suffix,
                                                   "l3": len(depts), "l4": len(communes)})
    try:
        cur.execute(f"CREATE TABLE {bak} AS SELECT id, parent_id, path FROM geo_region "
                    "WHERE country_code='FR' AND level IN (3,4)")
        cur.execute(f"ALTER TABLE {bak} ADD PRIMARY KEY (id)")
        cur.execute(f"SELECT COUNT(*) FROM {bak}")
        bak_n = cur.fetchone()[0]
        # 1) L3 parent + path
        cur.executemany("UPDATE geo_region SET parent_id=%s, path=%s WHERE id=%s AND country_code='FR' AND level=3",
                        [(d["new_parent"], d["new_path"], d["id"]) for d in depts])
        l3_updated = cur.rowcount
        # 2) L4 path（parent_id 已正确；按新 L3 path 重建）
        cur.executemany("UPDATE geo_region SET path=%s WHERE id=%s AND country_code='FR' AND level=4",
                        [(c["new_path"], c["id"]) for c in communes])
        l4_updated = cur.rowcount
        # 3) 校验（同连接）
        cur.execute("SELECT id, name, parent_id, path FROM geo_region WHERE country_code='FR' AND level=3 AND status=1")
        rows3 = cur.fetchall()
        by_id = {r[0]: r for r in rows3}
        reg_ids = {r["id"] for r in regions.values()}
        bad = []
        for did, name, pid, path in rows3:
            reg = next((d for d in depts if d["id"] == did), None)
            if pid not in reg_ids or path != reg["new_path"]:
                bad.append((did, name, pid, path))
        if bad:
            raise RuntimeError(f"L3 校验失败: {bad[:5]}")
        if any(p in by_id for _, _, p, _ in rows3):
            raise RuntimeError("L3 仍存在 L3→L3 父级")
        cur.execute("SELECT COUNT(*) FROM geo_region r JOIN geo_region p ON p.id=r.parent_id "
                    "WHERE r.country_code='FR' AND r.level=4 AND r.status=1 AND p.level<>3")
        if cur.fetchone()[0] != 0:
            raise RuntimeError("L4 父级非 L3 残留")
        cur.execute("SELECT COUNT(*) FROM geo_region r JOIN geo_region p ON p.id=r.parent_id "
                    "WHERE r.country_code='FR' AND r.level=4 AND r.status=1 AND r.path <> CONCAT(p.path, r.id, '/')")
        if cur.fetchone()[0] != 0:
            raise RuntimeError("L4 path 不一致残留")
        cur.execute("SELECT path FROM geo_region WHERE country_code='FR' AND name='Paris' AND level=3 AND status=1")
        paris = cur.fetchone()
        if not paris or not paris[0].endswith("/20006348/30165578/"):
            raise RuntimeError(f"Paris 路径校验失败: {paris}")
        conn.commit()
        finish_batch(batch_id, "SUCCESS", rows_read=bak_n, rows_written=l3_updated + l4_updated, backup_ref=f"{bak}({bak_n})")
        print(f"[apply] FR 层级修复：L3 更新={l3_updated}（父级错挂 {len(fixed_l3)}）；L4 path 更新={l4_updated:,}；"
              f"备份 {bak}({bak_n:,})；Paris path={paris[0]}；batch={batch_id}；{time.time()-started:.1f}s", flush=True)
        print(f"[rollback] 可执行：\n  /usr/bin/python3 scripts/geo/45_repair_fr_hierarchy.py --rollback --backup-suffix {args.backup_suffix}\n"
              "  清 Redis platform:geo:* 并重启/等待缓存过期", flush=True)
        return 0
    except Exception:
        conn.rollback()
        finish_batch(batch_id, "FAILED", rows_read=bak_n, error=repr(sys.exc_info()[1]))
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
    batch_id = start_batch("fr_hierarchy_rollback", source="FR_INSEE_REPAIR_2026", target="geo_region",
                           operator="cli", params={"backup": bak, "suffix": args.backup_suffix})
    try:
        cur.execute(f"SELECT COUNT(*) FROM {bak}")
        n = cur.fetchone()[0]
        cur.execute(f"UPDATE geo_region r JOIN {bak} b ON b.id=r.id "
                    "SET r.parent_id=b.parent_id, r.path=b.path WHERE r.country_code='FR' AND r.level IN (3,4)")
        restored = cur.rowcount
        conn.commit()
        finish_batch(batch_id, "SUCCESS", rows_read=n, rows_written=restored, backup_ref=bak)
        print(f"[rollback] 自 {bak} 恢复 FR L3/L4 parent_id/path {restored:,} 行（备份 {n:,}）；batch={batch_id}；{time.time()-started:.1f}s", flush=True)
        print("[next] 清 Redis platform:geo:*", flush=True)
        return 0
    except Exception:
        conn.rollback()
        finish_batch(batch_id, "FAILED", error=repr(sys.exc_info()[1]))
        raise
    finally:
        conn.close()


def main():
    ap = argparse.ArgumentParser(description="修复 FR 省→大区层级与路径")
    ap.add_argument("--apply", action="store_true", help="写库（缺省 dry-run）")
    ap.add_argument("--rollback", action="store_true", help="从备份表回滚")
    ap.add_argument("--backup-suffix", default=DEFAULT_SUFFIX, help=f"备份表后缀（默认 {DEFAULT_SUFFIX}）")
    args = ap.parse_args()
    if args.rollback:
        return rollback(args)
    return apply_repair(args)


if __name__ == "__main__":
    sys.exit(main())
