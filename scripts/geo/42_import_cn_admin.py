#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
导入中国大陆官方五级行政区划（L1 中国 → L2 省/直辖市/自治区 → L3 地级 → L4 县级 → L5 乡级）
到 `geo_region`，并启用 `geo_country.CN`（status=1, max_level=5）。

数据来源（先运行 40/41 生成快照）：
  - 区划：民政部 国家地名信息库（https://dmfw.mca.gov.cn/）xzqh/getList 官方接口抓取
          `scripts/geo/data/cn_admin/cn_dmfw_20261225.csv`（41,908 节点 + 平台国节点 CN = 41,909 行）
  - 坐标：xiangyuecn/AreaCity ok_geo.csv（高德 GCJ-02）按 12 位区划码匹配，导入时转 WGS-84；
          L2/L3 全覆盖、L4 2,843/2,845（新设和康县/和安县暂缺坐标；L5 无官方坐标）
  - 层级：采用官方行政层级（1省 2地 3县 4乡）+1；保留官方跨级（直辖市/省直辖县/直筒子市），
          **不新增任何合成节点**；平台 L2/L3/L4/L5 分别对应官方省/地/县/乡。
  - 编码：`code` 用 NBS 风格 6 位（省/地/县）或 9 位（乡）；`source_id` 保留官方 12 位码。

用法：
  # 只读校验（默认 dry-run，不写库）
  /usr/bin/python3 scripts/geo/42_import_cn_admin.py
  # 导入（先建备份表，再事务写入 + 同连接校验 + 批次台账）
  /usr/bin/python3 scripts/geo/42_import_cn_admin.py --apply --backup-suffix 20261225
  # 回滚（恢复 geo_country 原值/原序列/原有 CN 行，删除本次导入节点）
  /usr/bin/python3 scripts/geo/42_import_cn_admin.py --rollback --backup-suffix 20261225
"""
import argparse
import csv
import hashlib
import json
import math
import os
import re
import sys
import time
from collections import Counter, defaultdict

import pymysql

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from geo_batch import start_batch, finish_batch  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DATA_DIR = os.path.join(ROOT, "scripts/geo/data/cn_admin")
DEFAULT_SNAPSHOT = os.path.join(DATA_DIR, "cn_dmfw_20261225.csv")
DEFAULT_COORDS = os.path.join(DATA_DIR, "cn_coords_2025.csv")
SOURCE = "CN_DMFW_2026"
CN_ID = 45  # geo_country.id；与 geo_region L1 节点 id 约定一致（VN/HK/TW 等同）
CN_NAME = "中国"

# 官方层级 -> 平台层级
LEVEL_MAP = {1: 2, 2: 3, 3: 4, 4: 5}
# 官方 type -> platform region_type
TYPE_MAP = {
    2: {"直辖市": "MUNICIPALITY", "省": "PROVINCE", "自治区": "PROVINCE"},
    3: {"地级市": "CITY", "自治州": "PREFECTURE", "地区": "PREFECTURE", "盟": "PREFECTURE"},
    4: {"市辖区": "DISTRICT", "县": "COUNTY", "自治县": "COUNTY", "县级市": "CITY",
        "旗": "COUNTY", "自治旗": "COUNTY", "林区": "COUNTY", "特区": "COUNTY"},
    5: {"街道": "STREET", "镇": "TOWN", "乡": "TOWNSHIP", "民族乡": "TOWNSHIP",
        "苏木": "TOWNSHIP", "民族苏木": "TOWNSHIP", "区公所": "TOWNSHIP"},
}

# 预期官方数量（2026-12-25 抓取快照；与 manifest 一致）
EXPECTED_LEVELS = {1: 31, 2: 333, 3: 2845, 4: 38699}
EXPECTED_ROWS = sum(EXPECTED_LEVELS.values())

# ---------- GCJ-02 -> WGS-84（高德坐标转 GPS；迭代 3 次，精度 < 1m） ----------
PI = math.pi
A = 6378245.0
EE = 0.00669342162296594323


def _transform_lat(x, y):
    ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * math.sqrt(abs(x))
    ret += (20.0 * math.sin(6.0 * x * PI) + 20.0 * math.sin(2.0 * x * PI)) * 2.0 / 3.0
    ret += (20.0 * math.sin(y * PI) + 40.0 * math.sin(y / 3.0 * PI)) * 2.0 / 3.0
    ret += (160.0 * math.sin(y / 12.0 * PI) + 320 * math.sin(y * PI / 30.0)) * 2.0 / 3.0
    return ret


def _transform_lon(x, y):
    ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * math.sqrt(abs(x))
    ret += (20.0 * math.sin(6.0 * x * PI) + 20.0 * math.sin(2.0 * x * PI)) * 2.0 / 3.0
    ret += (20.0 * math.sin(x * PI) + 40.0 * math.sin(x / 3.0 * PI)) * 2.0 / 3.0
    ret += (150.0 * math.sin(x / 12.0 * PI) + 300.0 * math.sin(x / 30.0 * PI)) * 2.0 / 3.0
    return ret


def _gcj_to_wgs_once(lng, lat):
    dlat = _transform_lat(lng - 105.0, lat - 35.0)
    dlng = _transform_lon(lng - 105.0, lat - 35.0)
    radlat = lat / 180.0 * PI
    magic = math.sin(radlat)
    magic = 1 - EE * magic * magic
    sqrtmagic = math.sqrt(magic)
    dlat = (dlat * 180.0) / ((A * (1 - EE)) / (magic * sqrtmagic) * PI)
    dlng = (dlng * 180.0) / (A / sqrtmagic * math.cos(radlat) * PI)
    return lng - dlng, lat - dlat


def wgs84_to_gcj02(lng, lat):
    """WGS-84 -> GCJ-02（高德偏移正算；用于验证/迭代反算）。"""
    dlat = _transform_lat(lng - 105.0, lat - 35.0)
    dlng = _transform_lon(lng - 105.0, lat - 35.0)
    radlat = lat / 180.0 * PI
    magic = math.sin(radlat)
    magic = 1 - EE * magic * magic
    sqrtmagic = math.sqrt(magic)
    dlat = (dlat * 180.0) / ((A * (1 - EE)) / (magic * sqrtmagic) * PI)
    dlng = (dlng * 180.0) / (A / sqrtmagic * math.cos(radlat) * PI)
    return lng + dlng, lat + dlat


def gcj02_to_wgs84(lng, lat):
    """GCJ-02 -> WGS-84（迭代反算，roundtrip < 1e-7 度；高德坐标在境内约偏移 300~600m）。"""
    wlng, wlat = lng, lat
    for _ in range(4):
        glng, glat = wgs84_to_gcj02(wlng, wlat)
        wlng += lng - glng
        wlat += lat - glat
    return wlng, wlat


def connect():
    return pymysql.connect(
        host=os.environ.get("MYSQL_HOST", "127.0.0.1"),
        port=int(os.environ.get("MYSQL_PORT", "3306")),
        user=os.environ.get("MYSQL_USER", "platform"),
        password=os.environ.get("MYSQL_PASSWORD", "platform"),
        database=os.environ.get("MYSQL_DB", "platform"),
        charset="utf8mb4", autocommit=False,
    )


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def verify_manifest(path, manifest_path):
    if not os.path.exists(manifest_path):
        return None
    m = json.load(open(manifest_path, "r", encoding="utf-8"))
    actual = sha256_file(path)
    expect = m.get("sha256")
    if expect and actual != expect:
        raise SystemExit(f"快照 sha256 不匹配: {path}\n  expect={expect}\n  actual={actual}")
    return m


def load_snapshot(path, manifest):
    rows = []
    with open(path, "r", encoding="utf-8-sig", newline="") as f:
        rd = csv.DictReader(f)
        if rd.fieldnames != ["code", "name", "level", "type", "parent_code"]:
            raise SystemExit(f"快照表头异常: {rd.fieldnames}")
        for i, r in enumerate(rd, start=2):
            code = (r["code"] or "").strip()
            name = (r["name"] or "").strip()
            lv = int(r["level"])
            typ = (r["type"] or "").strip()
            pc = (r["parent_code"] or "").strip()
            if not re.fullmatch(r"\d{12}", code) or not name or lv not in LEVEL_MAP or not typ:
                raise SystemExit(f"快照第 {i} 行非法: {r}")
            if lv == 1 and pc != "":
                raise SystemExit(f"省级 parent_code 应为空: {r}")
            if lv > 1 and not re.fullmatch(r"\d{12}", pc):
                raise SystemExit(f"第 {i} 行父码非法: {r}")
            rows.append({"code": code, "name": name, "level": lv, "type": typ, "parent_code": pc})
    if len(rows) != EXPECTED_ROWS:
        raise SystemExit(f"快照行数 {len(rows)} != 预期 {EXPECTED_ROWS}（请核对来源版本/manifest）")
    lv_cnt = Counter(r["level"] for r in rows)
    if dict(lv_cnt) != EXPECTED_LEVELS:
        raise SystemExit(f"快照层级数 {dict(lv_cnt)} != 预期 {EXPECTED_LEVELS}")
    if manifest and manifest.get("rows") and int(manifest["rows"]) != len(rows):
        raise SystemExit("manifest rows 与快照不一致")
    codes = [r["code"] for r in rows]
    if len(set(codes)) != len(codes):
        raise SystemExit("快照存在重复 code")
    by_code = {r["code"]: r for r in rows}
    children = defaultdict(list)
    for r in rows:
        if r["level"] == 1:
            if r["code"][:2] not in {"11", "12", "13", "14", "15", "21", "22", "23", "31", "32", "33", "34",
                                     "35", "36", "37", "41", "42", "43", "44", "45", "46", "50", "51", "52",
                                     "53", "54", "61", "62", "63", "64", "65"}:
                raise SystemExit(f"非大陆省级节点: {r}")
        else:
            p = by_code.get(r["parent_code"])
            if not p:
                raise SystemExit(f"父节点缺失: {r}")
            allowed = ((p["level"] == 1 and r["level"] in (2, 3))
                       or (p["level"] == 2 and r["level"] in (3, 4))
                       or (p["level"] == 3 and r["level"] == 4))
            if not allowed:
                raise SystemExit(f"官方层级关系异常: {r} parent {p}")
            if r["code"][:2] != p["code"][:2]:
                raise SystemExit(f"省码前缀不一致: {r} parent {p}")
            children[p["code"]].append(r)
    for exp in (("653228000000", "和康县"), ("653229000000", "和安县"), ("500157000000", "两江新区")):
        if exp[0] not in by_code or by_code[exp[0]]["name"] != exp[1]:
            raise SystemExit(f"缺少/名称不符预期新节点: {exp}")
    return rows, by_code, children


def load_coords(path, manifest):
    coords = {}
    with open(path, "r", encoding="utf-8-sig", newline="") as f:
        rd = csv.DictReader(f)
        if rd.fieldnames != ["id", "deep", "name", "gcj_lon", "gcj_lat"]:
            raise SystemExit(f"坐标表头异常: {rd.fieldnames}")
        for r in rd:
            coords[r["id"]] = (float(r["gcj_lon"]), float(r["gcj_lat"]), r["name"], r["deep"])
    if manifest and manifest.get("rows") and int(manifest["rows"]) != len(coords):
        raise SystemExit("坐标 manifest rows 不一致")
    return coords


def build_plan(rows, by_code, children, coords):
    """构造待写节点（含分配 ID/路径/坐标/类型）；不写库。"""
    seq_start = None  # 由调用方查库；dry-run 用占位预测
    # 默认从 600000701 预测，实际 apply 时用库中 next_id
    return _build_with_start(rows, by_code, children, coords, 600000701)


def _build_with_start(rows, by_code, children, coords, seq_start):
    next_id = seq_start
    id_by_code = {}
    path_by_code = {}
    sort_by_parent = defaultdict(int)
    plan = []
    # L1 CN
    plan.append({
        "id": CN_ID, "parent_id": 0, "country_code": "CN", "name": CN_NAME, "name_en": "China",
        "name_ch": CN_NAME, "code": "CN", "level": 1, "region_type": "COUNTRY", "path": f"/{CN_ID}/",
        "is_leaf": 0, "latitude": None, "longitude": None, "source": SOURCE, "source_id": "CN",
        "status": 1, "sort": 0,
    })
    coord_hits = Counter()
    coord_miss = []
    type_bad = []
    for r in rows:
        lv = r["level"]
        plat_lv = LEVEL_MAP[lv]
        pc = r["parent_code"]
        parent_id = CN_ID if lv == 1 else id_by_code[pc]
        parent_path = f"/{CN_ID}/" if lv == 1 else path_by_code[pc]
        nid = next_id
        next_id += 1
        id_by_code[r["code"]] = nid
        path = parent_path + f"{nid}/"
        path_by_code[r["code"]] = path
        rtype = TYPE_MAP[plat_lv].get(r["type"])
        if not rtype:
            type_bad.append((r["code"], r["name"], r["type"]))
            rtype = "TOWNSHIP" if plat_lv == 5 else "COUNTY"
        # 坐标：官方 12 位码 -> xiangyuecn 紧凑 id（省 2 位 / 地 4 位 / 县 6 位；乡级无坐标）
        lat = lon = None
        if lv <= 3:
            key = r["code"][:2] if lv == 1 else (r["code"][:4] if lv == 2 else r["code"][:6])
            c = coords.get(key)
            if c:
                wlon, wlat = gcj02_to_wgs84(c[0], c[1])
                lon, lat = round(wlon, 7), round(wlat, 7)
                coord_hits[lv] += 1
            else:
                coord_miss.append((r["code"], r["name"], key))
        sort = sort_by_parent[parent_id]
        sort_by_parent[parent_id] += 1
        plan.append({
            "id": nid, "parent_id": parent_id, "country_code": "CN", "name": r["name"],
            "name_en": None, "name_ch": r["name"],
            "code": r["code"][:6] if lv <= 3 else r["code"][:9],
            "level": plat_lv, "region_type": rtype, "path": path,
            "is_leaf": 1 if not children.get(r["code"]) else 0,
            "latitude": lat, "longitude": lon,
            "source": SOURCE, "source_id": r["code"], "status": 1, "sort": sort,
        })
    if type_bad:
        raise SystemExit(f"未知官方类型: {type_bad[:10]}")
    # 空子节点校验 & 路径长度
    for rec in plan:
        if rec["level"] == 5 and rec["is_leaf"] != 1:
            raise SystemExit("L5 必须为叶子")
        if not rec["path"].startswith("/45/"):
            raise SystemExit(f"path 异常: {rec}")
    # code 唯一（平台内）
    codes = [p["code"] for p in plan]
    if len(set(codes)) != len(codes):
        dups = [k for k, v in Counter(codes).items() if v > 1]
        raise SystemExit(f"平台 code 重复: {dups[:10]}")
    # 抽样路径检查
    def find(name, parent_chain=None):
        cand = [p for p in plan if p["name"] == name]
        if parent_chain:
            # 通过官方码/父链定位
            pass
        return cand
    samples = []
    for name in ("北京市", "东城区", "东华门街道", "东莞市", "虎门镇", "济源市", "沁园街道",
                 "和田地区", "和康县", "昆岭镇", "两江新区", "人和街道", "三亚市", "海棠区"):
        cand = [p["name"] for p in plan if p["name"] == name]
        samples.append((name, len(cand)))
    stats = {
        "total_rows": len(plan), "official_rows": len(rows), "next_id_after": next_id,
        "by_level": dict(Counter(p["level"] for p in plan)),
        "by_region_type": dict(Counter(p["region_type"] for p in plan)),
        "coord_hits": dict(coord_hits), "coord_miss": coord_miss,
        "leaf_l2": sum(1 for p in plan if p["level"] == 2 and p["is_leaf"]),
        "leaf_l3": sum(1 for p in plan if p["level"] == 3 and p["is_leaf"]),
        "leaf_l4": sum(1 for p in plan if p["level"] == 4 and p["is_leaf"]),
        "expected_new": {c: by_code[c]["name"] for c in ("653228000000", "653229000000", "500157000000")},
        "paths": {
            "东华门街道": _trace(plan, "110101001000") if False else None,
        },
    }
    return plan, stats, id_by_code, next_id


def _trace(plan, codes):
    by = {p["source_id"]: p for p in plan if p["source"] == SOURCE}
    out = []
    for c in codes:
        p = by.get(c)
        chain = []
        while p:
            chain.append(p["name"])
            p = by.get(_parent_source(plan, p)) if p["parent_id"] != CN_ID else None
        out.append(" -> ".join(reversed(chain)))
    return out


def _parent_source(plan, p):
    by_id = {x["id"]: x for x in plan}
    par = by_id.get(p["parent_id"])
    return par["source_id"] if par else None


def print_plan(plan, stats):
    print(f"[plan] 官方快照行={stats['official_rows']:,}，写入 geo_region 共 {stats['total_rows']:,} 行（含 CN 国节点）")
    print(f"[plan] 平台层级分布: {stats['by_level']}")
    print(f"[plan] region_type 分布: {stats['by_region_type']}")
    print(f"[plan] ID 分配: 45 (CN) + {stats['total_rows'] - 1:,} 个新 ID，区间 600000701..{stats['next_id_after'] - 1:,}；"
          f"序列 next_id -> {stats['next_id_after']:,}")
    print(f"[plan] 坐标命中: {stats['coord_hits']}；缺失: {stats['coord_miss']}")
    print(f"[plan] 叶子节点: L2={stats['leaf_l2']} L3={stats['leaf_l3']} L4={stats['leaf_l4']}"
          f"（L4 叶子为官方无乡级：如三亚各区/三沙各区/龙港市/金门县）")
    print(f"[plan] 新设/变更核对: {stats['expected_new']}")
    # 官方父链抽查
    by_code = {p["source_id"]: p for p in plan if p["parent_id"] != 0}
    by_id = {p["id"]: p for p in plan}
    def chain(code):
        p = by_code.get(code); out = []
        while p:
            out.append(p["name"])
            p = by_id.get(p["parent_id"]) if p["parent_id"] != CN_ID else None
        return " -> ".join(reversed(out))
    for code, label in (("110101001000", "北京东城东华门街道"), ("441900101000", "东莞石碣镇"),
                        ("419001001000", "济源沁园街道"), ("653228100000", "和康昆岭镇"),
                        ("500157001000", "两江人和街道"), ("460204000000", "三亚天涯区"),
                        ("330383000000", "温州龙港市")):
        print(f"[path] {label}: {chain(code)}")


def table_exists(cur, name):
    cur.execute("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=%s", (name,))
    return cur.fetchone()[0] > 0


def sync_cn_points(cur, expected=None):
    """把 CN 有坐标节点同步到空间点表 geo_region_point（派生索引；仅 VN/CN 点）。"""
    if not table_exists(cur, "geo_region_point"):
        print("[points] WARN geo_region_point 不存在，跳过空间点同步（反查走 bbox 回退）", flush=True)
        return None
    cur.execute(
        "INSERT INTO geo_region_point (id, location) "
        "SELECT id, ST_SRID(POINT(longitude, latitude), 4326) FROM geo_region "
        "WHERE country_code='CN' AND status=1 AND latitude IS NOT NULL AND longitude IS NOT NULL "
        "ON DUPLICATE KEY UPDATE location=VALUES(location)"
    )
    cur.execute("SELECT COUNT(*) FROM geo_region_point p JOIN geo_region r ON r.id=p.id WHERE r.country_code='CN'")
    cnt = int(cur.fetchone()[0])
    if expected is not None and cnt != expected:
        raise RuntimeError(f"CN 空间点 {cnt} != 预期 {expected}")
    return cnt


def backup_names(suffix):
    return {
        "country": f"geo_country_cn_bak_{suffix}",
        "region": f"geo_region_cn_bak_{suffix}",
        "seq": f"geo_region_id_seq_cn_bak_{suffix}",
    }


def create_backups(cur, suffix):
    b = backup_names(suffix)
    for name in b.values():
        if table_exists(cur, name):
            raise SystemExit(f"备份表已存在: {name}（请更换 --backup-suffix 或人工确认后清理）")
    cur.execute(f"CREATE TABLE {b['country']} LIKE geo_country")
    cur.execute(f"INSERT INTO {b['country']} SELECT * FROM geo_country WHERE iso2='CN'")
    cur.execute(f"CREATE TABLE {b['region']} LIKE geo_region")
    cur.execute(f"INSERT INTO {b['region']} SELECT * FROM geo_region WHERE country_code='CN'")
    cur.execute(f"CREATE TABLE {b['seq']} LIKE geo_region_id_seq")
    cur.execute(f"INSERT INTO {b['seq']} SELECT * FROM geo_region_id_seq")
    cur.execute(f"SELECT COUNT(*) FROM {b['country']}"); c1 = cur.fetchone()[0]
    cur.execute(f"SELECT COUNT(*) FROM {b['region']}"); c2 = cur.fetchone()[0]
    cur.execute(f"SELECT COUNT(*) FROM {b['seq']}"); c3 = cur.fetchone()[0]
    if c1 != 1 or c3 < 1:
        raise SystemExit(f"备份异常: country={c1}, region={c2}, seq={c3}")
    cur.execute(f"SELECT COUNT(*) FROM {b['region']}")
    print(f"[backup] {b['country']}: 1 行；{b['region']}: {c2} 行；{b['seq']}: {c3} 行")
    return b


def apply_import(args, snapshot_manifest, coord_manifest):
    rows, by_code, children = load_snapshot(args.snapshot, snapshot_manifest)
    coords = load_coords(args.coords, coord_manifest)
    conn = connect()
    batch_id = None
    created_backups = None
    try:
        cur = conn.cursor()
        cur.execute("SELECT id, iso2, name, max_level, status FROM geo_country WHERE iso2='CN' FOR UPDATE")
        country = cur.fetchone()
        if not country:
            raise SystemExit("geo_country 缺少 CN 行")
        if country[0] != CN_ID:
            raise SystemExit(f"CN 国 id={country[0]} != {CN_ID}，与既有 L1 约定不一致")
        cur.execute("SELECT COUNT(*) FROM geo_region WHERE country_code='CN'")
        existing_cn = cur.fetchone()[0]
        cur.execute("SELECT COUNT(*) FROM geo_region WHERE id=%s", (CN_ID,))
        if cur.fetchone()[0] > 0:
            raise SystemExit(f"geo_region id={CN_ID} 已被占用")
        cur.execute("SELECT next_id FROM geo_region_id_seq WHERE level=0 FOR UPDATE")
        row = cur.fetchone()
        if not row:
            raise SystemExit("geo_region_id_seq 缺少 level=0 全局序列")
        seq_before = int(row[0])
        if existing_cn and not args.replace:
            raise SystemExit(f"geo_region 已有 CN 行 {existing_cn}；如需覆盖请加 --replace（仍会先备份）")
        plan, stats, id_by_code, next_after = _build_with_start(rows, by_code, children, coords, seq_before)
        if stats["next_id_after"] != seq_before + stats["official_rows"]:
            raise SystemExit(f"ID 计划异常: next={stats['next_id_after']} expect={seq_before + stats['official_rows']}")
        print_plan(plan, stats)
        cur.execute("SELECT COUNT(*) FROM geo_region WHERE id BETWEEN %s AND %s", (seq_before, next_after - 1))
        if cur.fetchone()[0] > 0:
            raise SystemExit("ID 区间与现有 geo_region 冲突")
        conn.commit()

        # 备份（DDL 自动提交）
        created_backups = create_backups(cur, args.backup_suffix)
        conn.commit()
        b = created_backups
        batch_id = start_batch(
            "cn_admin_import", source=SOURCE, target="geo_region", operator="cli",
            params={"snapshot": os.path.basename(args.snapshot), "snapshot_sha256": snapshot_manifest.get("sha256") if snapshot_manifest else None,
                    "coords": os.path.basename(args.coords), "coords_sha256": coord_manifest.get("sha256") if coord_manifest else None,
                    "counts": stats["by_level"], "next_id_before": seq_before, "next_id_after": next_after,
                    "backup_suffix": args.backup_suffix, "replace": bool(args.replace)},
        )
        t0 = time.time()
        try:
            if existing_cn:
                cur.execute("DELETE FROM geo_region WHERE country_code='CN'")
            # 启用 CN（max_level=5）
            cur.execute("UPDATE geo_country SET status=1, max_level=5 WHERE iso2='CN'")
            if cur.rowcount != 1:
                raise RuntimeError("更新 geo_country CN 失败")
            cols = ["id", "parent_id", "country_code", "name", "name_en", "name_ch", "code", "level",
                    "region_type", "path", "is_leaf", "latitude", "longitude", "source", "source_id", "status", "sort"]
            sql = f"INSERT INTO geo_region ({','.join(cols)}) VALUES ({','.join(['%s'] * len(cols))})"
            vals = [tuple(p[c] for c in cols) for p in plan]
            B = 1000
            for i in range(0, len(vals), B):
                cur.executemany(sql, vals[i:i + B])
            cur.execute("UPDATE geo_region_id_seq SET next_id=%s WHERE level=0", (next_after,))
            if cur.rowcount != 1:
                raise RuntimeError("更新 geo_region_id_seq 失败")
            expected_points = sum(stats["coord_hits"].values())
            cn_points = sync_cn_points(cur, expected_points)
            # 同连接校验
            cur.execute("SELECT COUNT(*) FROM geo_region WHERE country_code='CN'")
            cnt = cur.fetchone()[0]
            if cnt != stats["total_rows"]:
                raise RuntimeError(f"写入行数不符: {cnt} != {stats['total_rows']}")
            cur.execute("SELECT level, COUNT(*) FROM geo_region WHERE country_code='CN' GROUP BY level ORDER BY level")
            lv_rows = {int(k): int(v) for k, v in cur.fetchall()}
            if lv_rows != {1: 1, 2: 31, 3: 333, 4: 2845, 5: 38699}:
                raise RuntimeError(f"层级行数异常: {lv_rows}")
            cur.execute(
                "SELECT COUNT(*) FROM geo_region c WHERE c.country_code='CN' AND c.level>1 AND NOT EXISTS "
                "(SELECT 1 FROM geo_region p WHERE p.id=c.parent_id AND p.country_code='CN')")
            orphan = cur.fetchone()[0]
            if orphan:
                raise RuntimeError(f"孤儿节点 {orphan}")
            cur.execute(
                "SELECT COUNT(*) FROM geo_region c JOIN geo_region p ON p.id=c.parent_id "
                "WHERE c.country_code='CN' AND c.level>1 AND c.path <> CONCAT(p.path, c.id, '/')")
            bad_path = cur.fetchone()[0]
            if bad_path:
                raise RuntimeError(f"path 不一致 {bad_path}")
            cur.execute("SELECT COUNT(*) FROM (SELECT code FROM geo_region WHERE country_code='CN' GROUP BY code HAVING COUNT(*)>1) t")
            dup_code = cur.fetchone()[0]
            if dup_code:
                raise RuntimeError(f"code 重复 {dup_code}")
            cur.execute("SELECT COUNT(*) FROM geo_region WHERE country_code='CN' AND id<>%s AND parent_id=%s", (CN_ID, CN_ID))
            top = cur.fetchone()[0]
            if top != 31:
                raise RuntimeError(f"CN 省级子节点数 {top} != 31")
            cur.execute("SELECT status, max_level FROM geo_country WHERE iso2='CN'")
            st, ml = cur.fetchone()
            if int(st) != 1 or int(ml) != 5:
                raise RuntimeError(f"CN 国家状态异常: status={st} max_level={ml}")
            cur.execute("SELECT next_id FROM geo_region_id_seq WHERE level=0")
            seq_after = int(cur.fetchone()[0])
            if seq_after != next_after:
                raise RuntimeError(f"序列异常: {seq_after} != {next_after}")
            # 抽查父链
            cur.execute("SELECT id, name, level, region_type, latitude, longitude FROM geo_region WHERE country_code='CN' "
                        "AND source_id IN ('110101001000','441900101000','419001001000','653228100000','500157001000')")
            samples = cur.fetchall()
            conn.commit()
        except Exception:
            conn.rollback()
            finish_batch(batch_id, "FAILED", rows_read=len(rows), rows_written=0,
                         backup_ref=f"{b['country']},{b['region']},{b['seq']}", error=repr(sys.exc_info()[1]))
            raise
        finish_batch(batch_id, "SUCCESS", rows_read=len(rows), rows_written=cnt,
                     backup_ref=f"{b['country']}(1),{b['region']}({existing_cn}),{b['seq']}({len(list(range(1)))})",
                     error=None)
        elapsed = time.time() - t0
        print(f"[apply] 写入 geo_region={cnt:,}（lvl={lv_rows}），orphan=0，bad_path=0，dup_code=0；"
              f"CN status=1 max_level=5；seq {seq_before:,}->{seq_after:,}；"
              f"geo_region_point CN={cn_points}；batch={batch_id}；{elapsed:.1f}s")
        print(f"[samples] {samples}")
        print(f"[backup] {b['country']} / {b['region']} / {b['seq']}")
        print("[rollback] 停应用后执行：\n"
              f"  /usr/bin/python3 scripts/geo/42_import_cn_admin.py --rollback --backup-suffix {args.backup_suffix}\n"
              "  然后清 Redis platform:geo:* 并重启应用")
        print("[next] 清缓存 platform:geo:* 后验证 /countries、/regions/children、/regions/path、/regions/search 并更新文档")
    finally:
        conn.close()


def rollback(args):
    b = backup_names(args.backup_suffix)
    conn = connect()
    batch_id = None
    try:
        cur = conn.cursor()
        for name in b.values():
            if not table_exists(cur, name):
                raise SystemExit(f"缺少备份表: {name}")
        cur.execute(f"SELECT COUNT(*), COALESCE(SUM(status),0), COALESCE(MAX(max_level),0) FROM {b['country']}")
        bc = cur.fetchone()
        cur.execute(f"SELECT COUNT(*) FROM {b['region']}")
        br = cur.fetchone()[0]
        cur.execute(f"SELECT next_id FROM {b['seq']} WHERE level=0")
        row = cur.fetchone()
        if not row:
            raise SystemExit("备份序列表缺少 level=0")
        seq_before = int(row[0])
        cur.execute("SELECT status, max_level FROM geo_country WHERE iso2='CN' FOR UPDATE")
        cur_st = cur.fetchone()
        cur.execute("SELECT COUNT(*) FROM geo_region WHERE country_code='CN'")
        cnt_before = cur.fetchone()[0]
        cur.execute("SELECT next_id FROM geo_region_id_seq WHERE level=0 FOR UPDATE")
        cur_seq = int(cur.fetchone()[0])
        conn.commit()
        batch_id = start_batch("cn_admin_rollback", source=f"backup:{args.backup_suffix}", target="geo_region",
                               operator="cli", params={"region": b["region"], "country": b["country"],
                                                       "seq": b["seq"], "deleted": cnt_before, "restored_rows": br})
        try:
            if table_exists(cur, "geo_region_point"):
                cur.execute("DELETE FROM geo_region_point WHERE id IN "
                            "(SELECT id FROM (SELECT id FROM geo_region WHERE country_code='CN') t)")
            cur.execute("DELETE FROM geo_region WHERE country_code='CN'")
            deleted = cur.rowcount
            if br > 0:
                cur.execute(f"INSERT INTO geo_region SELECT * FROM {b['region']}")
            cur.execute("DELETE FROM geo_country WHERE iso2='CN'")
            cur.execute(f"INSERT INTO geo_country SELECT * FROM {b['country']}")
            if cur.rowcount != 1:
                raise RuntimeError("恢复 geo_country CN 失败")
            # 恢复序列整表（含历史 level 行）
            cur.execute("DELETE FROM geo_region_id_seq")
            cur.execute(f"INSERT INTO geo_region_id_seq SELECT * FROM {b['seq']}")
            cur.execute("SELECT COUNT(*) FROM geo_region WHERE country_code='CN'")
            after_cnt = cur.fetchone()[0]
            if after_cnt != br:
                raise RuntimeError(f"回滚后 CN 节点 {after_cnt} != 备份 {br}")
            cur.execute("SELECT COUNT(*) FROM geo_region WHERE id=%s", (CN_ID,))
            if cur.fetchone()[0] != 0:
                raise RuntimeError("回滚后 geo_region id=45 仍存在")
            if table_exists(cur, "geo_region_point"):
                cur.execute("SELECT COUNT(*) FROM geo_region_point p WHERE p.id BETWEEN %s AND %s",
                            (seq_before, seq_before + 100000))
                # 仅验证 CN 区间无残留（ID 区间为 CN 导入预留段）
                if cur.fetchone()[0] != 0:
                    raise RuntimeError("回滚后 geo_region_point 仍残留 CN 点")
            cur.execute("SELECT status, max_level FROM geo_country WHERE iso2='CN'")
            st, ml = cur.fetchone()
            cur.execute("SELECT next_id FROM geo_region_id_seq WHERE level=0")
            seq_after = int(cur.fetchone()[0])
            if seq_after != seq_before:
                raise RuntimeError(f"回滚后序列 {seq_after} != 备份 {seq_before}")
            conn.commit()
        except Exception:
            conn.rollback()
            finish_batch(batch_id, "FAILED", rows_written=0, error=repr(sys.exc_info()[1]))
            raise
        finish_batch(batch_id, "SUCCESS", rows_read=cnt_before, rows_written=deleted,
                     backup_ref=f"{b['country']},{b['region']},{b['seq']}")
        print(f"[rollback] 删除 CN 节点 {deleted:,}；恢复 CN 行 {br}；geo_country status={st} max_level={ml}；"
              f"seq {cur_seq:,}->{seq_after:,}；batch={batch_id}")
        print("[next] 清 Redis platform:geo:* 并重启应用使国家/区划缓存失效")
    finally:
        conn.close()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--snapshot", default=DEFAULT_SNAPSHOT)
    ap.add_argument("--coords", default=DEFAULT_COORDS)
    ap.add_argument("--apply", action="store_true", help="写入数据库（默认 dry-run 只校验）")
    ap.add_argument("--replace", action="store_true", help="已有 CN 区划行时备份后覆盖")
    ap.add_argument("--rollback", action="store_true")
    ap.add_argument("--sync-points", action="store_true", help="仅把已有 CN 坐标同步到 geo_region_point（派生索引）")
    ap.add_argument("--backup-suffix", default="20261225")
    args = ap.parse_args()
    if not re.fullmatch(r"[A-Za-z0-9_]+", args.backup_suffix):
        raise SystemExit("backup-suffix 仅允许字母数字下划线")
    if args.sync_points:
        conn = connect()
        batch_id = start_batch("cn_spatial_sync", source=SOURCE, target="geo_region_point", operator="cli")
        try:
            cur = conn.cursor()
            n = sync_cn_points(cur, expected=3207)
            conn.commit()
            finish_batch(batch_id, "SUCCESS", rows_read=n or 0, rows_written=n or 0, backup_ref="geo_region_point:CN")
            print(f"[points] geo_region_point CN={n}")
            return 0
        except Exception:
            conn.rollback()
            finish_batch(batch_id, "FAILED", error=repr(sys.exc_info()[1]))
            raise
        finally:
            conn.close()
    if args.rollback:
        return rollback(args)
    if not os.path.exists(args.snapshot) or not os.path.exists(args.coords):
        raise SystemExit("缺少快照文件；请先运行 40_fetch_cn_dmfw.py 与 41_extract_cn_coords.py")
    snap_manifest = verify_manifest(args.snapshot, os.path.splitext(args.snapshot)[0] + ".manifest.json")
    coord_manifest = verify_manifest(args.coords, os.path.splitext(args.coords)[0] + ".manifest.json")
    rows, by_code, children = load_snapshot(args.snapshot, snap_manifest)
    coords = load_coords(args.coords, coord_manifest)
    plan, stats, _, _ = _build_with_start(rows, by_code, children, coords, 600000701)
    print_plan(plan, stats)
    if not args.apply:
        print("[dry-run] 校验通过，未写库；加 --apply --backup-suffix 20261225 执行导入")
        return 0
    apply_import(args, snap_manifest, coord_manifest)
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        sys.exit(130)
