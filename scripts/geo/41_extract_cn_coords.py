#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
从 xiangyuecn/AreaCity-JsSpider-StatsGov 的 ok_geo.csv（省市区 3 级坐标边界，GCJ-02）
抽取中国大陆 L2-L4 的行政中心坐标，生成紧凑坐标快照（仅保留 id/名称/坐标，不含边界）。

数据来源：
  仓库 https://github.com/xiangyuecn/AreaCity-JsSpider-StatsGov （MIT）
  Release 2025.251231.260403（2026-04-03 更新）
  文件 ok_geo.csv.7z / ok_geo.csv（约 159MB；坐标为高德 GCJ-02）
  仅抽取中国大陆（31 省）deep 0/1/2（省/地/县）共 3,250 行；乡级坐标官方未提供，本快照不含。
坐标转换（GCJ-02 → WGS-84）在 `42_import_cn_admin.py` 中完成；本快照保留原始 GCJ-02 以便复核。

用法：
  /usr/bin/python3 scripts/geo/41_extract_cn_coords.py --geo /tmp/cn_admin/xy/geo/ok_geo.csv \\
      --output scripts/geo/data/cn_admin/cn_coords_2025.csv
"""
import argparse
import csv
import hashlib
import json
import os
import sys
from collections import Counter

MAINLAND = {str(x) for x in list(range(11, 16)) + list(range(21, 24)) + list(range(31, 38))
            + list(range(41, 47)) + [50, 51, 52, 53, 54, 61, 62, 63, 64, 65]}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--geo", default="/tmp/cn_admin/xy/geo/ok_geo.csv")
    ap.add_argument("--output", default="scripts/geo/data/cn_admin/cn_coords_2025.csv")
    ap.add_argument("--manifest", default=None)
    ap.add_argument("--level4", default=None, help="可选：ok_data_level4.csv，用于同时抽取 L2-L4 拼音（邮编匹配用）")
    ap.add_argument("--pinyin-output", default="scripts/geo/data/cn_admin/cn_pinyin_2025.csv")
    args = ap.parse_args()
    if not os.path.exists(args.geo):
        raise SystemExit(f"缺少 ok_geo.csv: {args.geo}（下载方式见脚本头注释/SOURCE.md）")
    csv.field_size_limit(10 ** 9)
    rows = []
    deep = Counter()
    with open(args.geo, "r", encoding="utf-8-sig", newline="") as f:
        rd = csv.reader(f)
        hdr = next(rd)
        if hdr[:6] != ["id", "pid", "deep", "name", "ext_path", "geo"]:
            raise SystemExit(f"ok_geo.csv 表头异常: {hdr}")
        for r in rd:
            if r[2] not in ("0", "1", "2"):
                continue
            if r[0][:2] not in MAINLAND:
                continue
            geo = (r[5] or "").strip().split()
            if len(geo) != 2:
                raise SystemExit(f"坐标异常 row id={r[0]} geo={r[5]!r}")
            lon, lat = float(geo[0]), float(geo[1])
            if not (73.0 <= lon <= 136.0 and 2.0 <= lat <= 54.0):
                raise SystemExit(f"坐标越界 id={r[0]} {lon},{lat}")
            rows.append((r[0], r[2], r[3], lon, lat))
            deep[r[2]] += 1
    if len(rows) != 3250:  # 31 + 370 + 2849（xiangyuecn 2025 数据；若源更新允许变化但需人工确认）
        print(f"[warn] 坐标行数 {len(rows)} != 预期 3,250（来源可能更新，继续）", flush=True)
    rows.sort(key=lambda x: (int(x[1]), x[0]))
    os.makedirs(os.path.dirname(os.path.abspath(args.output)), exist_ok=True)
    tmp = args.output + ".tmp"
    with open(tmp, "w", encoding="utf-8-sig", newline="") as f:
        w = csv.writer(f)
        w.writerow(["id", "deep", "name", "gcj_lon", "gcj_lat"])
        for row in rows:
            w.writerow([row[0], row[1], row[2], f"{row[3]:.6f}", f"{row[4]:.6f}"])
    os.replace(tmp, args.output)
    sha = hashlib.sha256(open(args.output, "rb").read()).hexdigest()
    manifest = {
        "source": "xiangyuecn/AreaCity-JsSpider-StatsGov ok_geo.csv (2025.251231.260403)",
        "source_url": "https://github.com/xiangyuecn/AreaCity-JsSpider-StatsGov/releases/tag/2025.251231.260403",
        "license": "MIT (repository); 坐标为高德 GCJ-02，使用前请遵守来源条款",
        "crs": "GCJ-02",
        "scope": "中国大陆 31 省 L2-L4 行政中心（deep 0/1/2）；不含乡级 L5",
        "rows": len(rows),
        "deep_counts": {f"deep{k}": v for k, v in sorted(deep.items())},
        "sha256": sha,
        "generated_at": __import__("time").strftime("%Y-%m-%d %H:%M:%S"),
    }
    with open(args.manifest or (os.path.splitext(args.output)[0] + ".manifest.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
        f.write("\n")
    if args.level4:
        if not os.path.exists(args.level4):
            raise SystemExit(f"缺少 ok_data_level4.csv: {args.level4}")
        main_p = {str(x) for x in list(range(11, 16)) + list(range(21, 24)) + list(range(31, 38))
                  + list(range(41, 47)) + [50, 51, 52, 53, 54, 61, 62, 63, 64, 65]}
        py_rows = []
        with open(args.level4, "r", encoding="utf-8-sig", newline="") as f:
            for r in csv.DictReader(f):
                if r["deep"] in ("0", "1", "2") and r["id"][:2] in main_p:
                    py_rows.append((r["id"], r["deep"], r["ext_name"], r["pinyin"].strip()))
        py_rows.sort(key=lambda x: (int(x[1]), x[0]))
        tmp2 = args.pinyin_output + ".tmp"
        with open(tmp2, "w", encoding="utf-8-sig", newline="") as f:
            w = csv.writer(f)
            w.writerow(["id", "deep", "name", "pinyin"])
            for row in py_rows:
                w.writerow(row)
        os.replace(tmp2, args.pinyin_output)
        py_sha = hashlib.sha256(open(args.pinyin_output, "rb").read()).hexdigest()
        py_manifest = {
            "source": "xiangyuecn/AreaCity-JsSpider-StatsGov ok_data_level4.csv (2025.251231.260403)",
            "source_url": "https://github.com/xiangyuecn/AreaCity-JsSpider-StatsGov/releases/tag/2025.251231.260403",
            "license": "MIT (repository)",
            "scope": "中国大陆 31 省 L2-L4 的拼音（邮编匹配辅助；不含乡级）",
            "rows": len(py_rows),
            "sha256": py_sha,
            "generated_at": __import__("time").strftime("%Y-%m-%d %H:%M:%S"),
        }
        with open(os.path.splitext(args.pinyin_output)[0] + ".manifest.json", "w", encoding="utf-8") as f:
            json.dump(py_manifest, f, ensure_ascii=False, indent=2)
            f.write("\n")
        print(f"[pinyin] {args.pinyin_output} rows={len(py_rows)} sha256={py_sha[:16]}", flush=True)
    print(json.dumps(manifest, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    sys.exit(main())
