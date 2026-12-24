#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
导入中国大陆邮编（GeoNames CN，CC BY 4.0 社区源；2,352 行）并按官方行政区划节点绑定。

背景：中国大陆此前无邮编数据；官方中国邮政无公开批量下载源。本脚本使用 GeoNames
`CN.zip`（2026-12-24 抓取，CC BY 4.0）作为**社区兜底源**，与官方行政区划（42 导入的
国家地名信息库 L1-L5）按「省 + 地级码 + 拼音」匹配绑定：
  - 地级市码（GeoNames admin2code 4 位）限定候选城市/区县；去除英文行政区后缀/民族词后
    与 xiangyuecn 2025 拼音（cn_pinyin_2025.csv）精确匹配；
  - 命中 L4 区县 → region_id=L4；命中 L3 地市 → region_id=L3（其下区县/乡镇通过 L3 继承）；
    仅命中省级 → region_id=NULL、province_region_id=L2；未命中仍写 province_region_id=L2
    并保留英文地名（可按省/英文名查询，不猜测绑定）；
  - `city_name`/`province_name` 使用匹配到的官方中文名；`city_name_norm` 与其一致，
    查询侧 `searchByCity` 为前缀匹配（「北京」可命中「北京市」）。
  - 坐标沿用 GeoNames 原值（WGS84，县级多为地级驻地近似）；来源仅作城市/区县邮编参考，
    非官方逐点邮编；覆盖与缺口见 docs/geo 中国报告。

用法：
  /usr/bin/python3 scripts/geo/43_import_cn_postal.py                 # dry-run
  /usr/bin/python3 scripts/geo/43_import_cn_postal.py --apply --backup-suffix 20261225
  /usr/bin/python3 scripts/geo/43_import_cn_postal.py --rollback --backup-suffix 20261225
"""
import argparse
import csv
import hashlib
import json
import os
import re
import sys
import time
import unicodedata
from collections import Counter, defaultdict

import pymysql

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from geo_batch import start_batch, finish_batch  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DATA_DIR = os.path.join(ROOT, "scripts/geo/data/cn_admin")
DEFAULT_SNAPSHOT = os.path.join(DATA_DIR, "cn_dmfw_20261225.csv")
DEFAULT_PINYIN = os.path.join(DATA_DIR, "cn_pinyin_2025.csv")
DEFAULT_CN_TXT = os.path.join(DATA_DIR, "geonames_cn_postal/CN.txt")
SOURCE = "GEONAMES"

A1_TO_PROV = {
    "Anhui": "34", "Beijing": "11", "Chongqing": "50", "Fujian": "35", "Gansu": "62",
    "Guangdong": "44", "Guangxi": "45", "Guizhou": "52", "Hainan": "46", "Hebei": "13",
    "Heilongjiang": "23", "Henan": "41", "Hubei": "42", "Hunan": "43", "Inner Mongolia": "15",
    "Jiangsu": "32", "Jiangxi": "36", "Jilin": "22", "Liaoning": "21", "Ningxia": "64",
    "Qinghai": "63", "Shaanxi": "61", "Shandong": "37", "Shanghai": "31", "Shanxi": "14",
    "Sichuan": "51", "Tianjin": "12", "Tibet": "54", "Xinjiang": "65", "Yunnan": "53", "Zhejiang": "33",
}
ADMIN_STOP = {
    "county", "district", "banner", "city", "prefecture", "town", "autonomous", "region",
    "league", "municipality", "parts", "of", "and", "new", "industrial", "park", "development",
    "zone", "high", "tech", "hi", "east", "west", "north", "south", "urban", "suburban",
    "central", "area", "areas", "ethnic", "township", "sumu",
}
ETHNIC = {
    "manchu", "mongol", "tibetan", "uygur", "uighur", "hui", "korean", "miao", "dong", "buyi",
    "tujia", "yi", "zhuang", "dai", "bai", "hani", "li", "lisu", "wa", "lahu", "naxi", "qiang",
    "tu", "salar", "kazakh", "kirghiz", "yugur", "bonan", "dongxiang", "mulam", "maonan",
    "gelao", "derung", "nu", "jino", "deang", "achang", "pumi", "pai", "lang", "she", "shui",
    "man", "yao",
}
PY_SUFFIX_TOKENS = {"xian", "shi", "qu", "qi", "zhen", "xiang"}


def connect():
    return pymysql.connect(
        host=os.environ.get("MYSQL_HOST", "127.0.0.1"), port=int(os.environ.get("MYSQL_PORT", "3306")),
        user=os.environ.get("MYSQL_USER", "platform"), password=os.environ.get("MYSQL_PASSWORD", "platform"),
        database=os.environ.get("MYSQL_DB", "platform"), charset="utf8mb4", autocommit=False,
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
    if m.get("sha256") and sha256_file(path) != m["sha256"]:
        raise SystemExit(f"sha256 不匹配: {path}")
    return m


def norm_name(name):
    """与 Java PostalCodeNormalizer.normalize 对齐（含中文保留；去空白/标点）。"""
    if not name:
        return ""
    trans = str.maketrans({"đ": "d", "ð": "d", "ø": "o", "ł": "l", "ß": "ss", "æ": "ae", "œ": "oe", "þ": "th"})
    s = unicodedata.normalize("NFKC", str(name)).strip().lower().translate(trans)
    s = unicodedata.normalize("NFD", s)
    s = "".join(ch for ch in s if unicodedata.category(ch) != "Mn")
    s = re.sub(r"[\W_]+", " ", s, flags=re.UNICODE).strip()
    for p in ("thanh pho ", "tinh ", "phuong ", "xa ", "quan ", "huyen ", "thi tran ", "dac khu ", "tp "):
        if s.startswith(p) and len(s) - len(p) >= 2:
            s = s[len(p):].strip()
            break
    return s.replace(" ", "")


def load_official(snapshot):
    rows = list(csv.DictReader(open(snapshot, encoding="utf-8-sig")))
    nodes = {}
    by_prov = defaultdict(list)
    for r in rows:
        code, lv, name = r["code"], int(r["level"]), r["name"]
        n = {"code": code, "name": name, "level": lv, "parent": r["parent_code"], "type": r["type"]}
        nodes[code] = n
        if lv == 1:
            n["prov"] = code
            by_prov[code[:2]].append(n)
        elif lv == 2:
            n["prov"] = code[:2]
        else:
            n["prov"] = code[:2]
    # 找到每个节点所属省码（用于 L3 区县关联城市）
    return rows, nodes, by_prov


def load_pinyin(path):
    py = {}
    for r in csv.DictReader(open(path, encoding="utf-8-sig")):
        py[r["id"]] = r["pinyin"].strip().lower()
    return py


def py_keys(pinyin):
    if not pinyin:
        return set()
    toks = [t for t in pinyin.split() if t]
    if not toks:
        return set()
    keys = {"".join(toks)}
    if len(toks) > 1 and toks[-1] in PY_SUFFIX_TOKENS:
        keys.add("".join(toks[:-1]))
    return keys


def build_matcher(rows, nodes, py):
    """构建官方 L2(地级/直辖市) 与 L3(区县) 匹配索引。"""
    provs = {r["code"][:2]: r for r in rows if int(r["level"]) == 1}
    cities = [n for n in nodes.values() if n["level"] == 2]
    counties = [n for n in nodes.values() if n["level"] == 3]
    for n in cities:
        n["pkeys"] = py_keys(py.get(n["code"][:4], ""))
        n["prov"] = n["code"][:2]
    for n in counties:
        # 省直辖县级市/直辖市辖区等 6 位码均可用；优先 6 位 id
        n["pkeys"] = py_keys(py.get(n["code"][:6], ""))
        n["prov"] = n["code"][:2]
    by_city4 = {c["code"][:4]: c for c in cities}
    children_of_city = defaultdict(list)
    for c in counties:
        children_of_city[c["code"][:4]].append(c)
    counties_by_prov = defaultdict(list)
    cities_by_prov = defaultdict(list)
    for c in counties:
        counties_by_prov[c["prov"]].append(c)
    for c in cities:
        cities_by_prov[c["prov"]].append(c)
    return {"provs": provs, "cities": cities, "counties": counties, "by_city4": by_city4,
            "children_of_city": children_of_city, "counties_by_prov": counties_by_prov,
            "cities_by_prov": cities_by_prov}


def place_keys(place):
    """英文地名 -> 拼音候选键（取首段；去行政/描述性词；民族词仅在剩余>1 时去除，避免误删 Yi/She/Li 等单字地名）。"""
    s = place.split(",")[0]
    s = re.sub(r"\(.*?\)", " ", s)
    toks = [t for t in re.findall(r"[A-Za-z]+", s.lower()) if t not in ADMIN_STOP]
    if not toks:
        return set()
    keys = {"".join(toks)}
    stripped = [t for t in toks if t not in ETHNIC]
    if stripped and stripped != toks:
        keys.add("".join(stripped))
    return keys


def match_row(r, m):
    """返回 (province_code, matched_node_or_None)；province_code 为 2 位省码。"""
    admin1, admin2 = r[3].strip(), r[6].strip()
    prov = A1_TO_PROV.get(admin1)
    if not prov:
        return None, None
    keys = place_keys(r[2])
    if not keys:
        return prov, None
    scope = []
    if len(admin2) == 4:
        city = m["by_city4"].get(admin2)
        if city and city["prov"] == prov:
            scope = [city] + m["children_of_city"].get(admin2, [])
        else:
            sc = [c for c in m["counties"] if c["code"][:4] == admin2 and c["prov"] == prov]
            if sc:
                scope = sc
    if not scope:
        scope = m["counties_by_prov"].get(prov, []) + m["cities_by_prov"].get(prov, [])
    # 1) 区县优先；2) 地级市；同层唯一才命中
    c_hits = [n for n in scope if n["level"] == 3 and (n["pkeys"] & keys)]
    if len(c_hits) == 1:
        return prov, c_hits[0]
    if len(c_hits) > 1:
        # 同名区县（如鼓楼区）：用 admin2code 限定后仍多命中则放弃
        return prov, None
    city_hits = [n for n in scope if n["level"] == 2 and (n["pkeys"] & keys)]
    if len(city_hits) == 1:
        return prov, city_hits[0]
    # 3) 省域唯一回退（仅当 scope 为城市范围且含区县/市未命中时；按区县/城市全胜唯一）
    if len(admin2) == 4:
        all_scope = m["counties_by_prov"].get(prov, []) + m["cities_by_prov"].get(prov, [])
        c_hits = [n for n in all_scope if n["level"] == 3 and (n["pkeys"] & keys)]
        if len(c_hits) == 1:
            return prov, c_hits[0]
    return prov, None


def build_rows(args):
    snap = verify_manifest(args.snapshot, os.path.splitext(args.snapshot)[0] + ".manifest.json")
    pym = verify_manifest(args.pinyin, os.path.splitext(args.pinyin)[0] + ".manifest.json")
    if not os.path.exists(args.cn_txt):
        raise SystemExit(f"缺少 GeoNames CN.txt: {args.cn_txt}")
    rows_off, nodes, _ = load_official(args.snapshot)
    py = load_pinyin(args.pinyin)
    m = build_matcher(rows_off, nodes, py)
    prov_name = {r["code"][:2]: r["name"] for r in rows_off if int(r["level"]) == 1}
    gn = []
    with open(args.cn_txt, "r", encoding="utf-8") as f:
        for line in f:
            p = line.rstrip("\n").split("\t")
            if len(p) < 12 or p[0] != "CN":
                continue
            gn.append(p)
    out = []
    stats = Counter()
    samples = []
    unmatched = []
    seen = set()
    for r in gn:
        prov, node = match_row(r, m)
        if not prov:
            stats["no_province"] += 1
            continue
        postal = r[1].strip()
        lat = float(r[9]) if r[9] else None
        lon = float(r[10]) if r[10] else None
        if not re.fullmatch(r"\d{6}", postal):
            stats["bad_postal"] += 1
            continue
        if prov not in prov_name:
            stats["no_province"] += 1
            continue
        pname = prov_name[prov]
        if node:
            city = node["name"]
            rid = node["code"] if node["level"] in (2, 3) else None
            rid_level = 3 if node["level"] == 2 else 4
            stats["match_L3" if node["level"] == 2 else "match_L4"] += 1
        else:
            city = r[2].strip()[:128]
            rid = None
            rid_level = None
            stats["unmatched"] += 1
            if len(unmatched) < 30:
                unmatched.append((r[2], r[3], r[6], postal))
        if len(city) > 128:
            city = city[:128]
        pname = pname[:128]
        cnorm, pnorm = norm_name(city), norm_name(pname)
        key = (postal, cnorm, pnorm)
        if key in seen:
            stats["dup_skip"] += 1
            continue
        seen.add(key)
        out.append({
            "country_code": "CN", "postal_code": postal, "city_name": city, "city_name_norm": cnorm,
            "province_name": pname, "province_name_norm": pnorm,
            "region_id": rid, "province_region_id": prov + "0" * 10,  # 12 位省码；apply 时解析为 geo_region.id
            "latitude": lat, "longitude": lon, "source": SOURCE, "source_id": None,
            "_rid_level": rid_level,
        })
        if len(samples) < 8:
            samples.append((r[1], r[2], "->", city, node["level"] if node else None, node["code"] if node else None))
    stats["rows_in"] = len(gn)
    stats["rows_out"] = len(out)
    stats["by_region_level"] = dict(Counter(("L3" if d["_rid_level"] == 3 else
                                             ("L4" if d["_rid_level"] == 4 else "province_only")) for d in out))
    covered_l3 = {d["region_id"] for d in out if d["region_id"] and d["region_id"] in {n["code"] for n in nodes.values() if n["level"] == 2}}
    covered_l4 = {d["region_id"] for d in out if d["region_id"] and d["region_id"] in {n["code"] for n in nodes.values() if n["level"] == 3}}
    stats["covered_l3"] = len(covered_l3)
    stats["covered_l4"] = len(covered_l4)
    stats["official_l3"] = sum(1 for n in nodes.values() if n["level"] == 2)
    stats["official_l4"] = sum(1 for n in nodes.values() if n["level"] == 3)
    return out, stats, samples, unmatched, (snap, pym)


def print_plan(out, stats, samples, unmatched):
    print(f"[plan] GeoNames CN 行={stats['rows_in']:,}，输出={stats['rows_out']:,}，去重跳过={stats.get('dup_skip', 0)}；"
          f"匹配 L4 区县={stats.get('match_L4', 0)}、L3 地市={stats.get('match_L3', 0)}、未匹配={stats.get('unmatched', 0)}")
    print(f"[plan] 覆盖官方节点：L3 地市 {stats['covered_l3']}/{stats['official_l3']}，"
          f"L4 区县 {stats['covered_l4']}/{stats['official_l4']}（未匹配行仍绑定省级 province_region_id）")
    print(f"[plan] 绑定分布（含省级兜底）: {stats['by_region_level']}")
    print("[plan] 匹配样本:", samples[:6])
    if unmatched:
        print("[plan] 未匹配样本:", unmatched[:12])


def table_exists(cur, name):
    cur.execute("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=%s", (name,))
    return cur.fetchone()[0] > 0


def backup_name(suffix):
    return f"geo_postal_code_cn_bak_{suffix}"


def apply_import(args, out, stats, manifests):
    snap, pym = manifests
    conn = connect()
    bname = backup_name(args.backup_suffix)
    batch_id = None
    try:
        cur = conn.cursor()
        cur.execute("SELECT status FROM geo_country WHERE iso2='CN'")
        row = cur.fetchone()
        if not row:
            raise SystemExit("geo_country 缺少 CN")
        cur.execute("SELECT COUNT(*) FROM geo_region WHERE country_code='CN' AND level=2")
        if cur.fetchone()[0] < 31:
            raise SystemExit("请先运行 42_import_cn_admin.py 导入 CN 区划（L2 需 31 个省）")
        # 官方 12 位码 -> geo_region.id（region_id 为 L3/L4 节点；province 为 L2）
        cur.execute("SELECT source_id, id FROM geo_region WHERE country_code='CN' AND level IN (2,3,4)")
        code2id = {r[0]: r[1] for r in cur.fetchall()}
        for d in out:
            d["province_region_id"] = code2id.get(d["province_region_id"])
            if not d["province_region_id"]:
                raise SystemExit(f"省级码未找到: {d}")
            if d["region_id"]:
                d["region_id"] = code2id.get(d["region_id"])
                if not d["region_id"]:
                    raise SystemExit(f"区划码未找到: {d}")
        if table_exists(cur, bname):
            raise SystemExit(f"备份表已存在: {bname}（请更换 --backup-suffix）")
        cur.execute("SELECT COUNT(*) FROM geo_postal_code WHERE country_code='CN'")
        existing = cur.fetchone()[0]
        conn.commit()
        cur.execute(f"CREATE TABLE {bname} LIKE geo_postal_code")
        cur.execute(f"INSERT INTO {bname} SELECT * FROM geo_postal_code WHERE country_code='CN'")
        conn.commit()
        batch_id = start_batch("cn_postal_import", source="GeoNames CN (CC BY 4.0)", target="geo_postal_code",
                               operator="cli", params={"rows_in": stats["rows_in"], "rows_out": stats["rows_out"],
                                                       "matched": {k: stats.get(k, 0) for k in ("match_L3", "match_L4", "unmatched")},
                                                       "snapshot_sha256": snap.get("sha256") if snap else None,
                                                       "pinyin_sha256": pym.get("sha256") if pym else None,
                                                       "backup": bname})
        t0 = time.time()
        try:
            cur.execute("DELETE FROM geo_postal_code WHERE country_code='CN'")
            cols = ["country_code", "postal_code", "city_name", "city_name_norm", "province_name",
                    "province_name_norm", "region_id", "province_region_id", "latitude", "longitude",
                    "source", "source_id"]
            sql = f"INSERT INTO geo_postal_code ({','.join(cols)}) VALUES ({','.join(['%s'] * len(cols))})"
            vals = [tuple(d[c] for c in cols) for d in out]
            for i in range(0, len(vals), 500):
                cur.executemany(sql, vals[i:i + 500])
            cur.execute("SELECT COUNT(*) FROM geo_postal_code WHERE country_code='CN'")
            cnt = cur.fetchone()[0]
            if cnt != len(out):
                raise RuntimeError(f"写入行数 {cnt} != {len(out)}")
            bad_region = cur.execute(
                "SELECT COUNT(*) FROM geo_postal_code p WHERE p.country_code='CN' AND p.region_id IS NOT NULL AND NOT EXISTS "
                "(SELECT 1 FROM geo_region r WHERE r.id=p.region_id AND r.country_code='CN' AND r.level IN (3,4))")
            bad_region = cur.fetchone()[0]
            bad_prov = cur.execute(
                "SELECT COUNT(*) FROM geo_postal_code p WHERE p.country_code='CN' AND (p.province_region_id IS NULL OR NOT EXISTS "
                "(SELECT 1 FROM geo_region r WHERE r.id=p.province_region_id AND r.country_code='CN' AND r.level=2))")
            bad_prov = cur.fetchone()[0]
            if bad_region or bad_prov:
                raise RuntimeError(f"悬空引用 region={bad_region} province={bad_prov}")
            cur.execute("SELECT COUNT(*) FROM geo_postal_code WHERE country_code='CN' AND source='GEONAMES'")
            gn_cnt = cur.fetchone()[0]
            conn.commit()
        except Exception:
            conn.rollback()
            finish_batch(batch_id, "FAILED", rows_read=stats["rows_in"], rows_written=0,
                         backup_ref=bname, error=repr(sys.exc_info()[1]))
            raise
        finish_batch(batch_id, "SUCCESS", rows_read=stats["rows_in"], rows_written=cnt,
                     backup_ref=f"{bname}({existing})")
        print(f"[apply] 写入 CN 邮编 {cnt:,} 行（GEONAMES={gn_cnt}）；DELETE 旧 CN={existing}；悬空 0；"
              f"batch={batch_id}；{time.time()-t0:.1f}s；备份 {bname}")
        print("[rollback] 停应用后执行：\n"
              f"  /usr/bin/python3 scripts/geo/43_import_cn_postal.py --rollback --backup-suffix {args.backup_suffix}\n"
              "  然后清缓存 platform:geo:postal:*")
        print("[next] 清 platform:geo:postal:*；运行 37/31 审计并验证 /postal-codes?countryCode=CN")
    finally:
        conn.close()


def rollback(args):
    bname = backup_name(args.backup_suffix)
    conn = connect()
    batch_id = None
    try:
        cur = conn.cursor()
        if not table_exists(cur, bname):
            raise SystemExit(f"缺少备份表: {bname}")
        cur.execute(f"SELECT COUNT(*) FROM {bname}")
        br = cur.fetchone()[0]
        cur.execute("SELECT COUNT(*) FROM geo_postal_code WHERE country_code='CN'")
        before = cur.fetchone()[0]
        conn.commit()
        batch_id = start_batch("cn_postal_rollback", source=f"backup:{bname}", target="geo_postal_code",
                               operator="cli", params={"deleted": before, "restored": br})
        try:
            cur.execute("DELETE FROM geo_postal_code WHERE country_code='CN'")
            deleted = cur.rowcount
            if br:
                cur.execute(f"INSERT INTO geo_postal_code SELECT * FROM {bname}")
            cur.execute("SELECT COUNT(*) FROM geo_postal_code WHERE country_code='CN'")
            after = cur.fetchone()[0]
            if after != br:
                raise RuntimeError(f"回滚后 CN 行 {after} != 备份 {br}")
            conn.commit()
        except Exception:
            conn.rollback()
            finish_batch(batch_id, "FAILED", error=repr(sys.exc_info()[1]))
            raise
        finish_batch(batch_id, "SUCCESS", rows_read=before, rows_written=deleted, backup_ref=f"{bname}({br})")
        print(f"[rollback] 删除 CN 邮编 {deleted:,}；恢复备份 {br}；batch={batch_id}")
    finally:
        conn.close()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--snapshot", default=DEFAULT_SNAPSHOT)
    ap.add_argument("--pinyin", default=DEFAULT_PINYIN)
    ap.add_argument("--cn-txt", default=DEFAULT_CN_TXT)
    ap.add_argument("--apply", action="store_true")
    ap.add_argument("--rollback", action="store_true")
    ap.add_argument("--backup-suffix", default="20261225")
    args = ap.parse_args()
    if not re.fullmatch(r"[A-Za-z0-9_]+", args.backup_suffix):
        raise SystemExit("backup-suffix 仅允许字母数字下划线")
    if args.rollback:
        return rollback(args)
    out, stats, samples, unmatched, manifests = build_rows(args)
    print_plan(out, stats, samples, unmatched)
    if not args.apply:
        print("[dry-run] 校验通过，未写库；加 --apply --backup-suffix 20261225 执行导入")
        return 0
    apply_import(args, out, stats, manifests)
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        sys.exit(130)
