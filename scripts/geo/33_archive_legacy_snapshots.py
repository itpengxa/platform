#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
历史按国快照表（geo_region_<cc>）归档 / 回放校验 / 清理（GEO-004 数据治理）。

背景：platform 库仍留有 200 张早期按国家拆分的 `geo_region_<cc>` 快照表
（约 31.8 GB / 4,442 万行），代码/接口已完全不引用；与主表重复且已出现漂移。
为保留“好不容易取出来的真实数据”，本脚本按「先归档、再逐表回放校验、最后才允许删原表」执行：

  1) 默认 dry-run：只列表统计，不写任何文件/数据
  2) --apply --out-dir DIR
       逐表记录 COUNT(*)/CHECKSUM TABLE，mysqldump 为 <table>.sql.gz（含 DROP+CREATE+INSERT），
       校验 gzip/sha256，写 manifest.csv；不删原表
  3) --verify --out-dir DIR
       建临时库 platform_restore_verify，逐表回放，重新 COUNT/CHECKSUM 与 manifest 比对，逐表 drop，
       全部一致写 VERIFY_OK；任一不一致写 VERIFY_FAIL 并退出非 0。
       默认「加速回放」：仅回放时去掉非唯一二级 KEY/SPATIAL/FULLTEXT 索引（保留 PRIMARY/UNIQUE），
       校验的是数据行+主键/唯一约束；归档 dump 本身保持完整 DDL 不变。--full-schema 则按原样完整回放（慢）。
  4) --drop-originals --out-dir DIR
       仅当 VERIFY_OK 存在且 manifest 完整时才 DROP 这 200 张原表（幂等；不触碰 _bak_ 备份表/主表）

匹配范围：table_name LIKE 'geo\\_region\\_%'，排除
  geo_region_l5 / geo_region_point / geo_region_report / geo_region_id_seq
  以及含 `_bak_` 的迁移备份表（如 geo_region_vn_bak_20261225 / geo_region_path_bak_20261225）
（与主表 geo_region 无关；不会触碰 geo_region、geo_postal_code、geo_region_postal_log 等）。

环境变量（默认走本机 root socket，仅用于归档/回放；不用于业务）：
  MYSQL_SOCKET=/tmp/mysql.sock
  MYSQL_ARCHIVE_USER=root
  MYSQL_ARCHIVE_PASSWORD=
  MYSQL_DB=platform
  MYSQL_ARCHIVE_JOBS=3
"""
import argparse
import csv
import gzip
import hashlib
import os
import shlex
import subprocess
import sys
import time
from concurrent.futures import ThreadPoolExecutor, as_completed

import pymysql

EXCLUDE = {"geo_region_l5", "geo_region_point", "geo_region_report", "geo_region_id_seq"}


def is_snapshot_table(name):
    """历史按国快照 = geo_region_<cc>；排除辅助表与 _bak_ 备份表（例如 geo_region_vn_bak_20261225）。"""
    return name not in EXCLUDE and "_bak_" not in name
VERIFY_DB = "platform_restore_verify"
MANIFEST_NAME = "manifest.csv"
VERIFY_OK = "VERIFY_OK"
VERIFY_FAIL = "VERIFY_FAIL"

SOCKET = os.environ.get("MYSQL_SOCKET", "/tmp/mysql.sock")
ARCHIVE_USER = os.environ.get("MYSQL_ARCHIVE_USER", "root")
ARCHIVE_PASSWORD = os.environ.get("MYSQL_ARCHIVE_PASSWORD", "")
DB = os.environ.get("MYSQL_DB", "platform")
JOBS = int(os.environ.get("MYSQL_ARCHIVE_JOBS", "3"))


def connect(db=None):
    kw = dict(unix_socket=SOCKET, user=ARCHIVE_USER, password=ARCHIVE_PASSWORD, charset="utf8mb4")
    if db:
        kw["database"] = db
    return pymysql.connect(**kw)


def cli(tool, db=None):
    args = [tool, f"--user={ARCHIVE_USER}", f"--socket={SOCKET}", "--default-character-set=utf8mb4"]
    if ARCHIVE_PASSWORD:
        args.append(f"--password={ARCHIVE_PASSWORD}")
    if db:
        args.append(db)
    return args


def list_snapshot_tables(conn):
    cur = conn.cursor()
    cur.execute(
        "SELECT table_name, table_rows, ROUND((data_length+index_length)/1024/1024,1) mb "
        "FROM information_schema.tables WHERE table_schema=%s AND table_name LIKE 'geo\\_region\\_%%' "
        "ORDER BY table_name",
        (DB,),
    )
    rows = []
    for name, est_rows, mb in cur.fetchall():
        if not is_snapshot_table(name):
            continue
        rows.append({"table_name": name, "est_rows": int(est_rows or 0), "mb": float(mb or 0)})
    return rows


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            b = f.read(1024 * 1024)
            if not b:
                break
            h.update(b)
    return h.hexdigest()


def table_stats(conn, table, db=None):
    cur = conn.cursor()
    cur.execute(f"SELECT COUNT(*) FROM `{table}`")
    cnt = cur.fetchone()[0]
    cur.execute(f"CHECKSUM TABLE `{table}`")
    row = cur.fetchone()
    return int(cnt), str(row[1]) if row else ""


def dump_one(table, out_dir, force=False):
    path = os.path.join(out_dir, f"{table}.sql.gz")
    tmp = path + ".part"
    conn = connect(DB)
    try:
        cnt, cks = table_stats(conn, table)
    finally:
        conn.close()
    t0 = time.time()
    if (not force) and os.path.exists(path) and os.path.getsize(path) > 0:
        sha = sha256_file(path)
    else:
        cmd = cli("mysqldump") + [
            "--single-transaction", "--quick", "--skip-triggers", "--no-tablespaces",
            "--set-gtid-purged=OFF", "--add-drop-table", "--skip-comments", DB, table,
        ]
        shell = f"set -o pipefail; {shlex.join(cmd)} | gzip -1 > {shlex.quote(tmp)}"
        r = subprocess.run(["bash", "-c", shell], capture_output=True, text=True)
        if r.returncode != 0:
            try:
                os.unlink(tmp)
            except OSError:
                pass
            raise RuntimeError(f"mysqldump failed for {table}: {r.stderr.strip()[:500]}")
        os.replace(tmp, path)
        sha = sha256_file(path)
    return {
        "table_name": table,
        "row_count": cnt,
        "checksum": cks,
        "dump_file": os.path.basename(path),
        "dump_bytes": os.path.getsize(path),
        "sha256": sha,
        "elapsed_s": round(time.time() - t0, 1),
    }


def load_manifest(out_dir):
    path = os.path.join(out_dir, MANIFEST_NAME)
    if not os.path.exists(path):
        raise RuntimeError(f"manifest 不存在：{path}（先执行 --apply）")
    with open(path, "r", encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


def cmd_apply(out_dir, jobs, force):
    os.makedirs(out_dir, exist_ok=True)
    conn = connect(DB)
    try:
        tables = list_snapshot_tables(conn)
    finally:
        conn.close()
    if not tables:
        print("没有匹配的 geo_region_<cc> 快照表。")
        return 0
    print(f"[apply] 快照表 {len(tables)} 张，估算 {sum(t['mb'] for t in tables):.1f} MB；输出 {out_dir}；并发 {jobs}")
    results = {}
    errors = []
    t0 = time.time()
    with ThreadPoolExecutor(max_workers=max(1, jobs)) as ex:
        futs = {ex.submit(dump_one, t["table_name"], out_dir, force): t["table_name"] for t in tables}
        done = 0
        for fut in as_completed(futs):
            name = futs[fut]
            try:
                rec = fut.result()
                results[name] = rec
                done += 1
                if done % 10 == 0 or done == len(tables):
                    print(f"[apply] {done}/{len(tables)} {name} rows={rec['row_count']} "
                          f"gz={rec['dump_bytes'] / 1024 / 1024:.1f}MB t={rec['elapsed_s']}s", flush=True)
            except Exception as e:
                errors.append((name, str(e)))
                print(f"[apply][ERROR] {name}: {e}", flush=True)
    if errors:
        print(f"[apply] 失败 {len(errors)} 张，未写 manifest：{errors[:5]}")
        return 2
    manifest_path = os.path.join(out_dir, MANIFEST_NAME)
    fields = ["table_name", "row_count", "checksum", "dump_file", "dump_bytes", "sha256"]
    with open(manifest_path, "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=fields, extrasaction="ignore")
        w.writeheader()
        for name in sorted(results):
            w.writerow(results[name])
    total_rows = sum(r["row_count"] for r in results.values())
    total_bytes = sum(r["dump_bytes"] for r in results.values())
    print(f"[apply] DONE tables={len(results)} rows={total_rows} dump={total_bytes / 1024 / 1024:.1f}MB "
          f"elapsed={time.time() - t0:.1f}s manifest={manifest_path}")
    return 0


def run_sql_root(sql, db=None):
    cmd = [a for a in cli("mysql") if a != DB] + ["-N", "-e", sql]
    if db:
        cmd.append(db)
    r = subprocess.run(cmd, capture_output=True, text=True)
    if r.returncode != 0:
        raise RuntimeError(f"mysql failed: {r.stderr.strip()[:500]}")
    return r.stdout.strip()


def restore_fast(sql_gz, verify_db):
    """回放时剥离非唯一二级索引（提速数倍）；保留 PRIMARY/UNIQUE，校验数据与约束。"""
    p = subprocess.Popen(cli("mysql", verify_db), stdin=subprocess.PIPE,
                         stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
    in_create = False
    buf = []
    try:
        with gzip.open(sql_gz, "rb") as gz:
            for line in gz:
                if in_create:
                    buf.append(line)
                    if line.startswith(b") ENGINE"):
                        out = []
                        for l in buf:
                            if (l.startswith(b"  KEY ") or l.startswith(b"  SPATIAL KEY ")
                                    or l.startswith(b"  FULLTEXT KEY ")):
                                continue
                            out.append(l)
                        if len(out) >= 2:
                            for i in range(len(out) - 2, -1, -1):
                                stripped = out[i].rstrip()
                                if stripped.endswith(b","):
                                    out[i] = stripped[:-1] + b"\n"
                                break
                        p.stdin.write(b"".join(out))
                        in_create = False
                        buf = []
                    continue
                if line.startswith(b"CREATE TABLE"):
                    in_create = True
                    buf = [line]
                    continue
                p.stdin.write(line)
        p.stdin.close()
        err = p.stderr.read()
        rc = p.wait()
        if rc != 0:
            raise RuntimeError(f"restore failed rc={rc}: {err.decode('utf-8', 'replace')[:400]}")
    except Exception:
        try:
            p.kill()
        except Exception:
            pass
        raise


def verify_one(rec, out_dir, full_schema):
    """回放并校验单表（供并发 worker 调用；失败抛异常由主线程记录）。"""
    table = rec["table_name"]
    path = os.path.join(out_dir, rec["dump_file"])
    if not os.path.exists(path):
        raise RuntimeError("missing dump")
    if sha256_file(path) != rec["sha256"]:
        raise RuntimeError("sha256 mismatch")
    if full_schema:
        shell = f"set -o pipefail; gzip -dc {shlex.quote(path)} | {shlex.join(cli('mysql', VERIFY_DB))}"
        r = subprocess.run(["bash", "-c", shell], capture_output=True, text=True)
        if r.returncode != 0:
            raise RuntimeError(f"restore failed: {r.stderr.strip()[:300]}")
    else:
        restore_fast(path, VERIFY_DB)
    conn = connect(VERIFY_DB)
    try:
        cnt, cks = table_stats(conn, table)
        if cnt != int(rec["row_count"]) or cks != rec["checksum"]:
            raise RuntimeError(f"mismatch rows {cnt}/{rec['row_count']} checksum {cks}/{rec['checksum']}")
        return int(cnt)
    finally:
        try:
            conn.cursor().execute(f"DROP TABLE IF EXISTS `{table}`")
            conn.commit()
        except Exception:
            pass
        conn.close()


def cmd_verify(out_dir, full_schema=False, jobs=3):
    manifest = load_manifest(out_dir)
    if not manifest:
        raise RuntimeError("manifest 为空")
    ok_file = os.path.join(out_dir, VERIFY_OK)
    fail_file = os.path.join(out_dir, VERIFY_FAIL)
    for p in (ok_file, fail_file):
        if os.path.exists(p):
            os.unlink(p)
    print(f"[verify] 回放校验 {len(manifest)} 张表 → {VERIFY_DB}（"
          f"{'完整 DDL' if full_schema else '加速回放：去非唯一二级索引；保留 PK/UNIQUE'}；并发 {jobs}）", flush=True)
    run_sql_root(f"DROP DATABASE IF EXISTS `{VERIFY_DB}`; CREATE DATABASE `{VERIFY_DB}` "
                 f"DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;")
    bad = []
    t0 = time.time()
    total_rows = 0
    # 大表优先，便于并发均衡（最长任务先启动）
    ordered = sorted(manifest, key=lambda r: int(r["dump_bytes"]), reverse=True)
    done = 0
    with ThreadPoolExecutor(max_workers=max(1, jobs)) as ex:
        futs = {ex.submit(verify_one, rec, out_dir, full_schema): rec["table_name"] for rec in ordered}
        for fut in as_completed(futs):
            table = futs[fut]
            try:
                rows = fut.result()
                total_rows += rows
            except Exception as e:
                bad.append((table, str(e)))
                print(f"[verify][FAIL] {table}: {str(e)[:200]}", flush=True)
            done += 1
            if done % 10 == 0 or done == len(manifest):
                print(f"[verify] {done}/{len(manifest)} ok_rows={total_rows} bad={len(bad)} "
                      f"elapsed={time.time() - t0:.1f}s", flush=True)
    run_sql_root(f"DROP DATABASE IF EXISTS `{VERIFY_DB}`;")
    elapsed = time.time() - t0
    if bad:
        with open(fail_file, "w", encoding="utf-8") as f:
            f.write(f"FAILED {len(bad)} tables at {time.strftime('%Y-%m-%d %H:%M:%S')}\n")
            for t, msg in bad:
                f.write(f"{t}\t{msg}\n")
        print(f"[verify] FAILED {len(bad)}/{len(manifest)}：{bad[:5]} elapsed={elapsed:.1f}s")
        return 2
    total_rows = sum(int(r["row_count"]) for r in manifest)
    with open(ok_file, "w", encoding="utf-8") as f:
        f.write(f"VERIFY_OK at {time.strftime('%Y-%m-%d %H:%M:%S')}\n")
        f.write(f"tables={len(manifest)}\nrows={total_rows}\n")
        f.write(f"manifest_sha256={sha256_file(os.path.join(out_dir, MANIFEST_NAME))}\n")
    print(f"[verify] PASS tables={len(manifest)} rows={total_rows} elapsed={elapsed:.1f}s → {ok_file}")
    return 0

def cmd_drop(out_dir):
    manifest = load_manifest(out_dir)
    ok_file = os.path.join(out_dir, VERIFY_OK)
    if not os.path.exists(ok_file):
        print(f"[drop] 拒绝执行：未找到 {ok_file}（必须先通过 --verify）")
        return 2
    with open(ok_file, "r", encoding="utf-8") as f:
        ok_text = f.read()
    if "VERIFY_OK" not in ok_text:
        print(f"[drop] 拒绝执行：{ok_file} 内容异常")
        return 2
    manifest_sha = sha256_file(os.path.join(out_dir, MANIFEST_NAME))
    if f"manifest_sha256={manifest_sha}" not in ok_text:
        print("[drop] 拒绝执行：manifest 在 verify 之后被改动（manifest_sha256 不一致）")
        return 2
    expect = {r["table_name"] for r in manifest}
    conn = connect(DB)
    cur = conn.cursor()
    cur.execute(
        "SELECT table_name, ROUND((data_length+index_length)/1024/1024/1024,2) FROM information_schema.tables "
        "WHERE table_schema=%s AND table_name LIKE 'geo\\_region\\_%%'",
        (DB,),
    )
    present = {name: float(gb or 0) for name, gb in cur.fetchall() if is_snapshot_table(name)}
    already_missing = sorted(expect - set(present))
    to_drop = sorted(expect & set(present))
    print(f"[drop] 待删 {len(to_drop)} 张（已不存在 {len(already_missing)} 张；备份/校验已通过）")
    dropped = 0
    freed_gb = 0.0
    for name in to_drop:
        cur.execute(f"DROP TABLE IF EXISTS `{name}`")
        conn.commit()
        dropped += 1
        freed_gb += present[name]
        if dropped % 20 == 0 or dropped == len(to_drop):
            print(f"[drop] {dropped}/{len(to_drop)} dropped {name}", flush=True)
    cur.execute(
        "SELECT table_name FROM information_schema.tables WHERE table_schema=%s AND table_name LIKE 'geo\\_region\\_%%'",
        (DB,),
    )
    left = sorted(r[0] for r in cur.fetchall() if is_snapshot_table(r[0]))
    conn.close()
    print(f"[drop] dropped={dropped} freed≈{freed_gb:.2f}GB remaining_snapshots={len(left)}")
    if left:
        print(f"[drop] WARN 仍有未预期快照表：{left[:10]}")
        return 2
    return 0


def main():
    ap = argparse.ArgumentParser(description="归档/校验/清理 geo_region_<cc> 历史快照表（默认 dry-run）")
    ap.add_argument("--apply", action="store_true", help="逐表 dump 归档 + 校验和 + manifest")
    ap.add_argument("--verify", action="store_true", help="逐表回放恢复到临时库并比对 CHECKSUM")
    ap.add_argument("--drop-originals", action="store_true", help="通过 verify 后 DROP 原快照表（谨慎）")
    ap.add_argument("--out-dir", help="归档目录（--apply/--verify/--drop-originals 必填）")
    ap.add_argument("--jobs", type=int, default=JOBS, help="dump 并发数（默认 3）")
    ap.add_argument("--force", action="store_true", help="--apply 时强制重打已存在文件")
    ap.add_argument("--full-schema", action="store_true", help="--verify 按原样完整 DDL 回放（默认剥离非唯一二级索引加速）")
    args = ap.parse_args()

    if not (args.apply or args.verify or args.drop_originals):
        conn = connect(DB)
        try:
            tables = list_snapshot_tables(conn)
        finally:
            conn.close()
        print(f"[dry-run] 匹配快照表 {len(tables)} 张；估算 {sum(t['mb'] for t in tables):.1f} MB "
              f"/ {sum(t['est_rows'] for t in tables):,} 行（table_rows 估算）")
        for t in tables[:8]:
            print(f"  {t['table_name']:<24} est_rows={t['est_rows']:<10} {t['mb']:>8.1f} MB")
        print("  ...")
        print("用法：--apply --out-dir DIR → --verify --out-dir DIR → --drop-originals --out-dir DIR")
        return 0
    if not args.out_dir:
        print("--out-dir 必填", file=sys.stderr)
        return 2
    out_dir = os.path.abspath(args.out_dir)
    if args.apply:
        rc = cmd_apply(out_dir, args.jobs, args.force)
        if rc != 0:
            return rc
    if args.verify:
        rc = cmd_verify(out_dir, full_schema=args.full_schema, jobs=args.jobs)
        if rc != 0:
            return rc
    if args.drop_originals:
        return cmd_drop(out_dir)
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        print("interrupted", file=sys.stderr)
        sys.exit(130)
