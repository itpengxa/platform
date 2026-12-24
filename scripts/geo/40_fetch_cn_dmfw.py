#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
从民政部「国家地名信息库」（https://dmfw.mca.gov.cn/）官方公开接口抓取中国大陆
五级行政区划（省/地级/县级/乡级），生成可复现快照 CSV（不写业务库）。

官方接口（页面 search.html / xzqh 树使用）：
  GET https://dmfw.mca.gov.cn/xzqh/getList?code=<12位区划码>
  - 不带 code：返回全国树到县级（省 level=1、地级 level=2、县级 level=3）；
  - 带地级 code：返回该地级 + 县级 + 乡级（level=4）；
  - 带县级 code：返回该县级 + 乡级；
  - 带直辖市/省直辖县级 code：返回其下区县/乡级。
  官方字段：code(12位), name, level(1省 2地 3县 4乡), type（省/直辖市/自治区/地级市/自治州/地区/盟/
  市辖区/县/自治县/县级市/旗/街道/镇/乡/民族乡/苏木/民族苏木/区公所 等）。

注意：
  - 只取中国大陆 31 个省级单位（11~65 开头；排除台湾/香港/澳门/国外）；
  - 保留官方层级（省→地→县→乡；直辖市/省直辖县可跨级；东莞/中山/嘉峪关/儋州等直筒子市乡级直挂地级）；
    不新增任何合成节点；
  - 本脚本只抓取官方区划；坐标由 `41_import_cn_admin.py` 从独立来源（xiangyuecn ok_geo）按区划码匹配并转 WGS84；
  - 原始响应默认缓存到 --raw-dir，支持中断续抓与离线重建（--offline）。

用法：
  /usr/bin/python3 scripts/geo/40_fetch_cn_dmfw.py --raw-dir /tmp/cn_admin/dmfw_raw \\
      --output scripts/geo/data/cn_admin/cn_dmfw_20261225.csv
  # 离线只从缓存重建：
  /usr/bin/python3 scripts/geo/40_fetch_cn_dmfw.py --offline --raw-dir ... --output ...
"""
import argparse
import concurrent.futures
import csv
import hashlib
import json
import os
import random
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from collections import Counter, defaultdict, deque

BASE = "https://dmfw.mca.gov.cn/xzqh/getList"
MAINLAND_PREFIXES = tuple(str(x) for x in list(range(11, 16)) + list(range(21, 24)) + list(range(31, 38))
                           + list(range(41, 47)) + [50, 51, 52, 53, 54, 61, 62, 63, 64, 65])
UA = "platform-geo-cn-import/1.0 (official dmfw.mca.gov.cn; contact: local)"
EXPECTED_CODES = {"653228000000": "和康县", "653229000000": "和安县", "500157000000": "两江新区"}


def is_mainland(code: str) -> bool:
    return len(code) == 12 and code[:2] in MAINLAND_PREFIXES


def cache_path(raw_dir: str, code: str) -> str:
    return os.path.join(raw_dir, ("root" if not code else f"xzqh_{code}") + ".json")


def fetch_raw(code: str, raw_dir: str, timeout: float, offline: bool) -> dict:
    """读取/抓取一个 xzqh 响应；缓存仅保留合法 JSON。"""
    path = cache_path(raw_dir, code)
    if os.path.exists(path):
        try:
            with open(path, "r", encoding="utf-8") as f:
                d = json.load(f)
            if isinstance(d, dict) and isinstance(d.get("data"), dict):
                return d
        except Exception:
            pass
    if offline:
        raise RuntimeError(f"offline 缓存缺失/损坏: {path}")
    url = BASE + (("?code=" + urllib.parse.quote(code)) if code else "?page=1&limit=5")
    last = None
    for attempt in range(1, 6):
        try:
            req = urllib.request.Request(url, headers={
                "User-Agent": UA, "Referer": "https://dmfw.mca.gov.cn/search.html",
                "Accept": "application/json, text/javascript, */*; q=0.01",
                "X-Requested-With": "XMLHttpRequest",
            })
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                body = resp.read()
            d = json.loads(body.decode("utf-8"))
            if not isinstance(d, dict) or not isinstance(d.get("data"), dict):
                raise RuntimeError(f"unexpected response keys={list(d)[:5] if isinstance(d, dict) else type(d)}")
            if code and str(d["data"].get("code")) != code:
                raise RuntimeError(f"response root code={d['data'].get('code')} != requested {code}")
            tmp = path + ".tmp"
            with open(tmp, "wb") as f:
                f.write(body)
            os.replace(tmp, path)
            return d
        except Exception as e:  # noqa: BLE001
            last = e
            if attempt < 5:
                time.sleep(min(8.0, 0.6 * (2 ** (attempt - 1)) + random.random() * 0.4))
    raise RuntimeError(f"fetch failed code={code or 'root'}: {last}")


def add_node(nodes: dict, parent: dict, n: dict, stats: Counter, source: str, depth_guard: int = 0):
    """递归纳入官方节点，记录父码；保持官方返回顺序。"""
    code = str(n.get("code") or "").strip()
    name = (n.get("name") or "").strip()
    level = int(n.get("level") or 0)
    ntype = (n.get("type") or "").strip()
    if not code or not name:
        return
    if not is_mainland(code):
        return  # 忽略台湾/港澳/国外等（由独立国家条目承载）
    if not re.fullmatch(r"\d{12}", code):
        raise RuntimeError(f"非法区划码: {code} {name}")
    parent_code = parent.get("code") if parent else ""
    old = nodes.get(code)
    if old:
        if old["name"] != name or old["level"] != level or old["type"] != ntype or old["parent_code"] != parent_code:
            raise RuntimeError(f"节点冲突 {code}: {old} vs {(name, level, ntype, parent_code)}")
    else:
        nodes[code] = {"code": code, "name": name, "level": level, "type": ntype,
                       "parent_code": parent_code, "source": source}
        stats[f"level{level}"] += 1
        stats[f"type:{ntype}"] += 1
    for c in (n.get("children") or []):
        add_node(nodes, n, c, stats, source, depth_guard + 1)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--raw-dir", default="/tmp/cn_admin/dmfw_raw")
    ap.add_argument("--output", default="scripts/geo/data/cn_admin/cn_dmfw_20261225.csv")
    ap.add_argument("--offline", action="store_true", help="只用缓存重建快照，不发请求")
    ap.add_argument("--timeout", type=float, default=40.0)
    ap.add_argument("--workers", type=int, default=6)
    ap.add_argument("--manifest", default=None)
    args = ap.parse_args()
    os.makedirs(args.raw_dir, exist_ok=True)

    t0 = time.time()
    root = fetch_raw("", args.raw_dir, args.timeout, args.offline)
    stats = Counter()
    nodes = {}
    root_node = root["data"]
    # 根节点 code=00（非区划）不纳入，直接挂载其省级子节点
    for child in (root_node.get("children") or []):
        add_node(nodes, {}, child, stats, "root")

    # root 下：省(level1) 的子节点可能为地级(level2) 或 直辖市区县/省直辖县级(level3)
    provinces = [n for n in (root_node.get("children") or []) if is_mainland(str(n.get("code") or ""))]
    if len(provinces) != 31:
        raise RuntimeError(f"省级单位应为 31，实际 {len(provinces)}: {[p.get('name') for p in provinces]}")
    city_codes = []
    direct_unit_codes = []
    for p in provinces:
        for c in (p.get("children") or []):
            lv = int(c.get("level") or 0)
            if lv == 2:
                city_codes.append(str(c["code"]))
            elif lv == 3:
                direct_unit_codes.append(str(c["code"]))
            else:
                raise RuntimeError(f"省 {p.get('name')} 下意外层级 {lv}: {c.get('code')} {c.get('name')}")
    print(f"[root] provinces={len(provinces)} cities={len(city_codes)} direct_units={len(direct_unit_codes)}", flush=True)

    # 地级：一次调用返回 地级+县级+乡级（直筒子市直接返回乡级）
    def fetch_city(code):
        return code, fetch_raw(code, args.raw_dir, args.timeout, args.offline)

    with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as ex:
        futs = {ex.submit(fetch_city, c): c for c in city_codes}
        done = 0
        for fut in concurrent.futures.as_completed(futs):
            code = futs[fut]
            _, d = fut.result()
            data = d["data"]
            # 以地级响应根为准补齐/校验（父节点应为所属省）
            parent = next((n for n in nodes.values() if n["level"] == 1 and code.startswith(n["code"][:2])), None)
            if parent is None:
                raise RuntimeError(f"地级 {code} 找不到所属省")
            add_node(nodes, parent, data, stats, f"city:{code}")
            done += 1
            if done % 50 == 0 or done == len(city_codes):
                print(f"[city] {done}/{len(city_codes)} elapsed={time.time()-t0:.1f}s", flush=True)

    # 找到所有尚缺乡级子节点的县级节点（ municipality districts / province-direct units / 任何 city 响应未带乡级的县）
    children_by_parent = defaultdict(list)
    for n in nodes.values():
        children_by_parent[n["parent_code"]].append(n)
    unit_codes = []
    for n in nodes.values():
        if n["level"] == 3:
            has_l4 = any(c["level"] == 4 for c in children_by_parent.get(n["code"], []))
            if not has_l4:
                unit_codes.append(n["code"])
    print(f"[units] need township fetch: {len(unit_codes)}", flush=True)

    def fetch_unit(code):
        return code, fetch_raw(code, args.raw_dir, args.timeout, args.offline)

    with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as ex:
        futs = {ex.submit(fetch_unit, code): code for code in unit_codes}
        done = 0
        for fut in concurrent.futures.as_completed(futs):
            code = futs[fut]
            _, d = fut.result()
            data = d["data"]
            unit = nodes.get(code)
            if unit is None:
                raise RuntimeError(f"县级 {code} 不在已抓取树中")
            parent = nodes.get(unit["parent_code"])
            if parent is None:
                raise RuntimeError(f"县级 {code} 父节点 {unit['parent_code']} 不在已抓取树中")
            # 响应根为已存在的县级节点；以既有父节点挂载，add_node 会校验并递归其乡级子节点
            add_node(nodes, parent, data, stats, f"unit:{code}")
            done += 1
            if done % 40 == 0 or done == len(unit_codes):
                print(f"[unit] {done}/{len(unit_codes)} elapsed={time.time()-t0:.1f}s", flush=True)

    # ---------- 校验 ----------
    provinces_ok = sum(1 for n in nodes.values() if n["level"] == 1)
    if provinces_ok != 31:
        raise RuntimeError(f"最终省级节点 {provinces_ok} != 31")
    codes = set(nodes)
    errors = []
    parent_children = defaultdict(list)
    for n in nodes.values():
        parent_children[n["parent_code"]].append(n)
        p = n["parent_code"]
        if n["level"] == 1:
            if p != "":
                errors.append(f"省 {n['code']} parent={p}")
            continue
        if not p or p not in codes:
            errors.append(f"节点 {n['code']} {n['name']} 父码缺失 {p}")
            continue
        plv = nodes[p]["level"]
        if not ((n["level"] == 2 and plv == 1) or (n["level"] == 3 and plv in (1, 2))
                or (n["level"] == 4 and plv in (2, 3))):
            errors.append(f"层级异常 {n['code']} L{n['level']} parent {p} L{plv}")
        if not n["code"].startswith(p[:2]):
            errors.append(f"省码前缀不一致 {n['code']} {n['name']} parent {p}")
    for exp_code, exp_name in EXPECTED_CODES.items():
        if exp_code not in nodes:
            errors.append(f"缺少预期新节点 {exp_code} {exp_name}")
        elif nodes[exp_code]["name"] != exp_name:
            errors.append(f"预期节点名称不符 {exp_code}: {nodes[exp_code]['name']} != {exp_name}")
    if errors:
        raise RuntimeError("校验失败:\n  " + "\n  ".join(errors[:30]))
    # 无乡级子节点的县级/地级（直筒子市应有乡级；县通常至少 1 个乡级）
    empty_l3 = sorted(n["code"] + n["name"] for n in nodes.values() if n["level"] == 3
                      and not any(c["level"] == 4 for c in parent_children.get(n["code"], [])))
    empty_l2 = sorted(n["code"] + n["name"] for n in nodes.values() if n["level"] == 2
                      and not parent_children.get(n["code"], []))
    # 发现：县下无乡级（如三沙市西沙区/南沙区等可能为 0，保留告警）
    print(f"[check] l3_without_township={len(empty_l3)} {empty_l3[:10]}", flush=True)
    print(f"[check] l2_without_children={len(empty_l2)} {empty_l2[:10]}", flush=True)

    # ---------- 输出 CSV（保持省顺序 -> BFS；给 import 稳定顺序） ----------
    ordered = []
    province_nodes = [n for n in provinces if n["code"] in nodes]
    # 省按官方 root 顺序；其余按 code 排序（保证稳定），同级 sort 在 import 时取序号
    def walk_order(n):
        ordered.append(n)
        for c in sorted(parent_children.get(n["code"], []), key=lambda x: x["code"]):
            walk_order(c)
    for p in province_nodes:
        walk_order(nodes[p["code"]])
    assert len(ordered) == len(nodes), (len(ordered), len(nodes))
    parent_children_sorted = {k: sorted(v, key=lambda x: x["code"]) for k, v in parent_children.items()}

    os.makedirs(os.path.dirname(os.path.abspath(args.output)), exist_ok=True)
    tmp = args.output + ".tmp"
    with open(tmp, "w", encoding="utf-8-sig", newline="") as f:
        w = csv.writer(f)
        w.writerow(["code", "name", "level", "type", "parent_code"])
        for n in ordered:
            w.writerow([n["code"], n["name"], n["level"], n["type"], n["parent_code"]])
    os.replace(tmp, args.output)
    sha = hashlib.sha256(open(args.output, "rb").read()).hexdigest()
    level_counts = Counter(n["level"] for n in ordered)
    type_counts = Counter(n["type"] for n in ordered)
    summary = {
        "source": "民政部 国家地名信息库（https://dmfw.mca.gov.cn/）官方 xzqh/getList 接口",
        "fetched_at": time.strftime("%Y-%m-%d %H:%M:%S %z"),
        "snapshot": os.path.basename(args.output),
        "rows": len(ordered),
        "sha256": sha,
        "level_counts": {f"L{k}": v for k, v in sorted(level_counts.items())},
        "type_counts": dict(type_counts.most_common()),
        "provinces": [{"code": n["code"], "name": n["name"]} for n in province_nodes],
        "expected_new_units": {k: nodes[k]["name"] for k in EXPECTED_CODES},
        "l3_without_township": empty_l3,
        "l2_without_children": empty_l2,
        "raw_files": len([x for x in os.listdir(args.raw_dir) if x.endswith(".json")]),
        "elapsed_s": round(time.time() - t0, 1),
    }
    manifest = args.manifest or (os.path.splitext(args.output)[0] + ".manifest.json")
    with open(manifest, "w", encoding="utf-8") as f:
        json.dump(summary, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print(json.dumps({k: summary[k] for k in ("rows", "sha256", "level_counts", "l3_without_township",
                                               "l2_without_children", "expected_new_units", "elapsed_s")},
                     ensure_ascii=False, indent=2), flush=True)
    print(f"[written] {args.output}\n[manifest] {manifest}", flush=True)


if __name__ == "__main__":
    sys.exit(main())
