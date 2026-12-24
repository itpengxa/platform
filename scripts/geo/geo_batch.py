#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
数据批次台账（geo_import_batch，GEO-004）辅助：供 30/32/34/35 等治理脚本记录每次 --apply。
表不存在时优雅降级（warn 后跳过，不阻断业务脚本）；dry-run 不落库。
"""
import json
import os
import sys
from datetime import datetime

import pymysql


def _connect():
    return pymysql.connect(
        host=os.environ.get("MYSQL_HOST", "127.0.0.1"),
        port=int(os.environ.get("MYSQL_PORT", "3306")),
        user=os.environ.get("MYSQL_USER", "platform"),
        password=os.environ.get("MYSQL_PASSWORD", "platform"),
        database=os.environ.get("MYSQL_DB", "platform"),
        charset="utf8mb4",
        autocommit=True,
    )


def _table_exists(conn):
    with conn.cursor() as cur:
        cur.execute(
            "SELECT COUNT(*) FROM information_schema.tables "
            "WHERE table_schema=DATABASE() AND table_name='geo_import_batch'"
        )
        return cur.fetchone()[0] > 0


def start_batch(job, source=None, target=None, operator=None, params=None):
    """插入 RUNNING 批次并返回 batch_id；表不存在或异常时返回 None。"""
    try:
        conn = _connect()
        try:
            if not _table_exists(conn):
                print("[batch] WARN geo_import_batch 不存在（请先执行 sql/geo_import_batch_009.sql 或 Flyway V9），跳过批次台账")
                return None
            params_json = json.dumps(params or {}, ensure_ascii=False, default=str)
            with conn.cursor() as cur:
                cur.execute(
                    "INSERT INTO geo_import_batch "
                    "(job, source, target, status, params_json, operator) "
                    "VALUES (%s, %s, %s, 'RUNNING', %s, %s)",
                    (job, source, target, params_json, operator or os.environ.get("USER") or "cli"),
                )
                return cur.lastrowid
        finally:
            conn.close()
    except Exception as e:  # noqa: BLE001
        print(f"[batch] WARN start_batch failed: {e}")
        return None


def finish_batch(batch_id, status, rows_read=0, rows_written=0, rows_skipped=0, rows_failed=0,
                 backup_ref=None, error=None):
    """收尾批次（SUCCESS/FAILED/DRY_RUN）；失败不抛异常。"""
    if not batch_id:
        return
    try:
        conn = _connect()
        try:
            with conn.cursor() as cur:
                cur.execute(
                    "UPDATE geo_import_batch SET status=%s, rows_read=%s, rows_written=%s, "
                    "rows_skipped=%s, rows_failed=%s, backup_ref=%s, error_message=%s, "
                    "finished_at=CURRENT_TIMESTAMP(3) WHERE id=%s",
                    (status, int(rows_read), int(rows_written), int(rows_skipped), int(rows_failed),
                     (backup_ref or "")[:512] or None, (error or "")[:1024] or None, batch_id),
                )
        finally:
            conn.close()
    except Exception as e:  # noqa: BLE001
        print(f"[batch] WARN finish_batch failed: {e}")


def now_text():
    return datetime.now().strftime("%Y-%m-%d %H:%M:%S")
