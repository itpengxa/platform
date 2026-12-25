#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
高保功能本地自测（只读 HTTP；不写库）：
  A. 部署健康：/actuator/health、OpenAPI 51 paths + 分组 api/admin + Swagger 下拉、文档说明完整性（接口/参数/字段/Tag）、页面入口、CN 启用
  B. 功能一：IP → 经纬度 → 详细地址（必带邮编）  /api/geo/v1/geocode/ip
  C. 功能二：国家 + 城市 / 区划 → 邮政编码        /api/geo/v1/postal-codes
  D. 回归：VN 反查含邮编、CN 反查（含/不含 countryCode）、JP 邮编
  E. 多国重点（越南/印度/印尼/欧洲）：反查、城市/区划邮编、区域搜索兜底、多国 IP 定位

默认针对本地 test profile（ http://127.0.0.1:8088 ，无鉴权）；online 可加 --token。
用法：
  /usr/bin/python3 scripts/ci/smoke_high_trust_local.py
  /usr/bin/python3 scripts/ci/smoke_high_trust_local.py --base http://127.0.0.1:8088 --token XXX 2>&1 | tee /tmp/smoke.log
"""
import argparse
import json
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime

PASS, FAIL, WARN, INFO = [], [], [], []


def record(bucket, name, detail=""):
    bucket.append((name, detail))
    tag = {id(PASS): "PASS", id(FAIL): "FAIL", id(WARN): "WARN", id(INFO): "INFO"}[id(bucket)]
    print(f"[{tag}] {name}" + (f" — {detail}" if detail else ""), flush=True)


class Client:
    def __init__(self, base, token=None):
        self.base = base.rstrip("/")
        self.headers = {"Accept": "application/json"}
        if token:
            self.headers["X-Platform-Token"] = token

    def get(self, path, params=None, raw=False):
        url = self.base + path
        if params:
            url += "?" + urllib.parse.urlencode(params)
        last = None
        for attempt in range(1, 6):
            try:
                req = urllib.request.Request(url, headers=self.headers)
                with urllib.request.urlopen(req, timeout=45) as r:
                    body = r.read()
                    time.sleep(0.18)
                    if raw:
                        return r.status, body.decode("utf-8", "replace")
                    return r.status, json.loads(body.decode("utf-8"))
            except urllib.error.HTTPError as e:
                body = e.read()
                if e.code == 429:
                    time.sleep(0.9 + attempt * 0.2)
                    last = e
                    continue
                time.sleep(0.18)
                try:
                    return e.code, json.loads(body.decode("utf-8"))
                except Exception:
                    return e.code, body.decode("utf-8", "replace")
            except Exception as e:  # noqa: BLE001
                last = e
                time.sleep(0.5 * attempt)
        raise RuntimeError(f"GET {url} failed: {last}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://127.0.0.1:8088")
    ap.add_argument("--token", default=None, help="online profile token（test 不需要）")
    args = ap.parse_args()
    c = Client(args.base, args.token)
    print(f"# 高保功能本地自测  base={args.base}  time={datetime.now().strftime('%Y-%m-%d %H:%M:%S')}", flush=True)

    # ---------------- A. 部署健康 ----------------
    st, health = c.get("/actuator/health")
    record(PASS if st == 200 and isinstance(health, dict) and health.get("status") == "UP" else FAIL,
           "A1 /actuator/health = UP", str(health))
    st, docs = c.get("/v3/api-docs")
    paths = set((docs or {}).get("paths", {})) if isinstance(docs, dict) else set()
    ok = st == 200 and len(paths) == 51 and {"/api/geo/v1/geocode/ip", "/api/geo/v1/postal-codes",
                                            "/api/geo/v1/geocode/reverse"} <= paths
    record(PASS if ok else FAIL, "A2 OpenAPI 51 paths 含 IP/邮编/反查", f"paths={len(paths)}")
    st, body = c.get("/api/validator", raw=True)
    record(PASS if st == 200 and "html" in body.lower() else FAIL, "A3 本地 API 调试页 /api/validator", f"http={st}")
    st, body = c.get("/api/picker", raw=True)
    record(PASS if st == 200 and ("geo-picker" in body or "html" in body.lower()) else FAIL,
           "A4 地区选择器 /api/picker（跟随跳转）", f"http={st}")
    st, body = c.get("/geo-validator.html", raw=True)
    record(PASS if st == 200 and "html" in body.lower() else FAIL, "A5 /geo-validator.html", f"http={st}")
    st, body = c.get("/swagger-ui/index.html", raw=True)
    record(PASS if st == 200 and "swagger" in body.lower() else FAIL, "A6 Swagger UI", f"http={st}")
    st, d = c.get("/api/geo/v1/countries")
    countries = (d or {}).get("data") or []
    cn = next((x for x in countries if x.get("iso2") == "CN"), None)
    record(PASS if st == 200 and cn and cn.get("maxLevel") == 5 and len(countries) == 228 else FAIL,
           "A7 国家列表含 CN 且 maxLevel=5", f"count={len(countries)}, CN={cn}")
    st1, g_api = c.get("/v3/api-docs/api")
    st2, g_admin = c.get("/v3/api-docs/admin")
    st3, cfg = c.get("/v3/api-docs/swagger-config")
    api_paths = set((g_api or {}).get("paths", {})) if isinstance(g_api, dict) else set()
    admin_paths = set((g_admin or {}).get("paths", {})) if isinstance(g_admin, dict) else set()
    urls = (cfg or {}).get("urls") or []
    ok = (st1 == 200 and st2 == 200 and st3 == 200
          and len(api_paths) == 10 and all(p.startswith("/api/") for p in api_paths)
          and len(admin_paths) == 41 and all(p.startswith("/admin/") for p in admin_paths)
          and [u.get("name") for u in urls] == ["API 接口", "Admin 管理接口"]
          and [u.get("url") for u in urls] == ["/v3/api-docs/api", "/v3/api-docs/admin"]
          and {"/api/geo/v1/geocode/ip", "/api/platform/v1/auth/token/issue"} <= api_paths
          and {"/admin/geo/v1/regions", "/admin/platform/v1/stats/overview"} <= admin_paths)
    record(PASS if ok else FAIL, "A8 Swagger 分组下拉：API 接口(10) / Admin 管理接口(41)",
           f"api={len(api_paths)}, admin={len(admin_paths)}, urls={urls}")
    # A9 文档完整性：每个接口有 summary/description、每个参数有说明、每个 Schema 字段有说明、Tag 为中文业务分组
    st_doc, all_doc = c.get("/v3/api-docs")
    all_paths = (all_doc or {}).get("paths", {}) if isinstance(all_doc, dict) else {}
    bad_doc = []
    n_ops = n_params = n_fields = n_schemas = 0
    for path, ops in all_paths.items():
        for method, op in ops.items():
            n_ops += 1
            where = f"{method.upper()} {path}"
            if not (op.get("summary") or "").strip() or not (op.get("description") or "").strip():
                bad_doc.append(where + ":缺少 summary/description")
            tags = op.get("tags") or []
            if not tags or any(t.endswith("-controller") for t in tags):
                bad_doc.append(where + ":Tag 为默认类名或缺失")
            for prm in op.get("parameters") or []:
                n_params += 1
                if not (prm.get("description") or "").strip():
                    bad_doc.append(where + ":参数 " + str(prm.get("name")) + " 缺少说明")
            if op.get("requestBody") and not (op["requestBody"].get("description") or "").strip():
                bad_doc.append(where + ":请求体缺少说明")
    schemas = ((all_doc or {}).get("components") or {}).get("schemas") or {}
    for name, sch in schemas.items():
        n_schemas += 1
        wrapper = name.startswith("Result") or name.startswith("PageResult")
        if not wrapper and not (sch.get("description") or "").strip():
            bad_doc.append("Schema " + name + ":缺少类说明")
        for fname, fsch in (sch.get("properties") or {}).items():
            n_fields += 1
            if not (fsch.get("description") or "").strip():
                bad_doc.append(f"Schema {name}.{fname}:缺少字段说明")
    def group_missing_fields(doc):
        miss = 0
        for _n, _s in ((doc or {}).get("components") or {}).get("schemas", {}).items():
            for _fn, _fs in (_s.get("properties") or {}).items():
                if not (_fs.get("description") or "").strip():
                    miss += 1
        return miss
    grp_miss = group_missing_fields(g_api) + group_missing_fields(g_admin)
    doc_ok = (st_doc == 200 and n_ops == 55 and n_params >= 40 and n_schemas >= 70 and n_fields >= 350
              and not bad_doc and grp_miss == 0)
    record(PASS if doc_ok else FAIL, "A9 Swagger 文档说明完整性（接口/参数/请求体/字段说明、中文业务 Tag、分组文档字段）",
           f"ops={n_ops}, params={n_params}, schemas={n_schemas}, fields={n_fields}, group_missing_fields={grp_miss}"
           if not bad_doc else f"缺失 {len(bad_doc)} 处: {bad_doc[:5]}")

    # ---------------- B. 功能一：IP → 经纬度 → 详细地址+邮编 ----------------
    def ip_lookup(ip, lang):
        p = {"lang": lang}
        if ip is not None:
            p["ip"] = ip
        st, d = c.get("/api/geo/v1/geocode/ip", p)
        return st, d

    # B1 8.8.8.8 zh
    st, d = ip_lookup("8.8.8.8", "zh")
    x = (d or {}).get("data") or {}
    addr = x.get("address") or {}
    ok = (st == 200 and d.get("code") == 0 and x.get("countryCode") == "US"
          and 24 <= (x.get("latitude") or 0) <= 50 and -125 <= (x.get("longitude") or 0) <= -66
          and re.fullmatch(r"\d{5}", x.get("postalCode") or "") is not None
          and addr.get("postcode") == x.get("postalCode")
          and x.get("postalCode") in (x.get("postcodes") or [])
          and bool(x.get("displayName")) and x.get("regionId") is not None and bool(x.get("source")))
    record(PASS if ok else FAIL, "B1 IP 8.8.8.8(zh) → 经纬度 + 详细地址 + 邮编",
           f"lat={x.get('latitude')}, lon={x.get('longitude')}, city={x.get('city')}, postal={x.get('postalCode')}, "
           f"addr.postcode={addr.get('postcode')}, display={x.get('displayName')}, source={x.get('source')}, "
           f"reverseSource={x.get('reverseSource')}")
    # B2 8.8.8.8 en + zh 本地化 + 缓存
    st2, d2 = ip_lookup("8.8.8.8", "en")
    x2 = (d2 or {}).get("data") or {}
    a2 = x2.get("address") or {}
    ok = (st2 == 200 and d2.get("code") == 0 and x2.get("countryCode") == "US"
          and a2.get("country") == "United States" and addr.get("country") == "美国"
          and x2.get("postalCode") == x.get("postalCode") and x2.get("latitude") == x.get("latitude"))
    record(PASS if ok else FAIL, "B2 IP 8.8.8.8(en vs zh) → 语言本地化一致 + 结果稳定",
           f"en.country={a2.get('country')}, zh.country={addr.get('country')}, postal={x2.get('postalCode')}")
    cached = False
    if shutil.which("redis-cli"):
        try:
            out = subprocess.run(["redis-cli", "--scan", "--pattern", "platform:geo:ip:8.8.8.8:*"],
                                 capture_output=True, text=True, timeout=5).stdout
            cached = "platform:geo:ip:8.8.8.8:zh" in out and "platform:geo:ip:8.8.8.8:en" in out
        except Exception:  # noqa: BLE001
            pass
    record(PASS if cached else WARN, "B3 IP 结果缓存 key（platform:geo:ip:8.8.8.8:{zh,en}）",
           "redis 命中" if cached else "未检测到 redis-cli/缓存 key（如用外部 Redis 可忽略）")

    # B4 1.1.1.1 en
    st, d = ip_lookup("1.1.1.1", "en")
    x = (d or {}).get("data") or {}
    addr = x.get("address") or {}
    ok = (st == 200 and d.get("code") == 0 and x.get("countryCode") == "AU"
          and -45 <= (x.get("latitude") or 0) <= -10 and 110 <= (x.get("longitude") or 0) <= 160
          and re.fullmatch(r"\d{4}", x.get("postalCode") or "") is not None
          and addr.get("postcode") == x.get("postalCode") and bool(x.get("displayName"))
          and x.get("regionId") is not None)
    record(PASS if ok else FAIL, "B4 IP 1.1.1.1(en) → 澳大利亚/布里斯班 + 邮编",
           f"lat={x.get('latitude')}, lon={x.get('longitude')}, display={x.get('displayName')}, "
           f"postal={x.get('postalCode')}, addr.postcode={addr.get('postcode')}")

    # B5 114.114.114.114 zh（中国 IP → 本库反查到区县 + 邮编）
    st, d = ip_lookup("114.114.114.114", "zh")
    x = (d or {}).get("data") or {}
    addr = x.get("address") or {}
    dn = x.get("displayName") or ""
    ok = (st == 200 and d.get("code") == 0 and x.get("countryCode") == "CN"
          and x.get("reverseSource") == "local"
          and all(k in dn for k in ("中国", "济南", "历下区"))
          and x.get("postalCode") == "250000" and addr.get("postcode") == "250000"
          and addr.get("county") == "历下区" and "250000" in (x.get("postcodes") or [])
          and x.get("regionId") is not None and x.get("latitude") is not None)
    record(PASS if ok else FAIL, "B5 IP 114.114.114.114(zh) → 中国/山东省/济南市/历下区 + 250000",
           f"lat/lon={x.get('latitude')},{x.get('longitude')}, display={dn}, postal={x.get('postalCode')}, "
           f"addr.county={addr.get('county')}, reverseSource={x.get('reverseSource')}, regionId={x.get('regionId')}")

    # B6 223.5.5.5 en（中国 IP，英文地址国家/城市 + 本地区县）
    st, d = ip_lookup("223.5.5.5", "en")
    x = (d or {}).get("data") or {}
    addr = x.get("address") or {}
    dn = x.get("displayName") or ""
    ok = (st == 200 and d.get("code") == 0 and x.get("countryCode") == "CN"
          and x.get("reverseSource") == "local"
          and all(k in dn for k in ("杭州市", "拱墅区"))
          and x.get("postalCode") == "310000" and addr.get("postcode") == "310000"
          and addr.get("country") == "China" and addr.get("city") == "杭州市"
          and addr.get("county") == "拱墅区" and "310000" in (x.get("postcodes") or []))
    record(PASS if ok else FAIL, "B6 IP 223.5.5.5(en) → 中国/浙江省/杭州市/拱墅区 + 310000",
           f"display={dn}, postal={x.get('postalCode')}, addr.country={addr.get('country')}, "
           f"addr.city={addr.get('city')}, addr.county={addr.get('county')}")

    # B7 IPv6
    st, d = ip_lookup("2400:3200::1", "zh")
    x = (d or {}).get("data") or {}
    addr = x.get("address") or {}
    ok = (st == 200 and d.get("code") == 0 and x.get("countryCode") == "CN"
          and x.get("reverseSource") == "local"
          and re.fullmatch(r"\d{6}", x.get("postalCode") or "") is not None
          and addr.get("postcode") == x.get("postalCode") and "中国" in (x.get("displayName") or "")
          and x.get("ip") == "2400:3200::1")
    record(PASS if ok else FAIL, "B7 IPv6 2400:3200::1(zh) → 中国 + 邮编 + 详细地址",
           f"ip={x.get('ip')}, display={x.get('displayName')}, postal={x.get('postalCode')}, "
           f"addr.postcode={addr.get('postcode')}")

    # B8 非法/内网 IP 校验
    err_cases = [("127.0.0.1", "loopback"), ("10.0.0.1", "private"), ("192.168.1.1", "private"),
                 ("example.com", "hostname"), (None, "missing→remoteAddr")]
    bad = []
    for ip, label in err_cases:
        st, d = ip_lookup(ip, "zh")
        if not (d.get("code") == 40004 and "IP" in (d.get("message") or "")):
            bad.append((label, ip, d.get("code")))
    record(PASS if not bad else FAIL, "B8 非法/内网/域名/缺省 IP → 40004（5 例）",
           "全部拒绝" if not bad else f"异常: {bad}")

    # ---------------- C. 功能二：国家/城市/区划 → 邮编 ----------------
    def search_region(country, keyword, exact, path_part=None):
        st, d = c.get("/api/geo/v1/regions/search", {"countryCode": country, "keyword": keyword, "limit": 10})
        for r in (d or {}).get("data") or []:
            if r.get("name") == exact and (path_part is None or path_part in (r.get("fullPathName") or "")):
                return r
        return None

    def postal(params):
        st, d = c.get("/api/geo/v1/postal-codes", params)
        return st, d

    dx = search_region("CN", "大兴区", "大兴区", "北京市")
    xf = search_region("CN", "兴丰街道", "兴丰街道", "大兴区")
    cf = search_region("CN", "长丰县", "长丰县", "合肥市")
    sh = search_region("CN", "水湖镇", "水湖镇", "长丰县")
    bj = search_region("CN", "北京市", "北京市")
    ah = search_region("CN", "安徽省", "安徽省")
    dc = search_region("CN", "东城区", "东城区", "北京市")
    holiday = search_region("JP", "飯田橋", "飯田橋", "千代田区")
    ok = all(x is not None for x in (dx, xf, cf, sh, bj, ah, dc, holiday))
    record(PASS if ok else FAIL, "C1 搜索获取 CN/JP 区划 ID（大兴区/兴丰街道/长丰县/水湖镇/北京市/安徽省/东城区/飯田橋）",
           f"dx={dx and dx['id']}, xf={xf and xf['id']}, cf={cf and cf['id']}, sh={sh and sh['id']}, "
           f"bj={bj and bj['id']}, ah={ah and ah['id']}, dc={dc and dc['id']}, holiday={holiday and holiday['id']}")

    # C2 国家+城市
    st, d = postal({"countryCode": "CN", "city": "长丰", "limit": 5})
    rows = (d or {}).get("data") or []
    ok = st == 200 and d.get("code") == 0 and any(r.get("postalCode") == "231100" and r.get("cityName") == "长丰县"
                                                 and r.get("provinceName") == "安徽省" and r.get("regionId") == cf["id"] for r in rows)
    record(PASS if ok else FAIL, "C2 CN+city=长丰 → 231100 长丰县/安徽省（绑定 L4）",
           f"rows={[(r.get('postalCode'), r.get('cityName'), r.get('provinceName'), r.get('regionId')) for r in rows[:3]]}")
    st, d = postal({"countryCode": "CN", "city": "合肥", "limit": 5})
    rows = (d or {}).get("data") or []
    ok = st == 200 and any(r.get("postalCode") == "230000" and r.get("cityName") == "合肥市" for r in rows)
    record(PASS if ok else FAIL, "C3 CN+city=合肥 → 230000 合肥市", f"rows={[(r.get('postalCode'), r.get('cityName')) for r in rows[:3]]}")
    st, d = postal({"countryCode": "CN", "city": "北京", "limit": 20})
    rows = (d or {}).get("data") or []
    ok = st == 200 and any(r.get("postalCode") == "100000" for r in rows) and all(r.get("provinceName") == "北京市" for r in rows)
    record(PASS if ok else FAIL, "C4 CN+city=北京 → 100000 等（全部北京市）", f"n={len(rows)}, sample={[(r.get('postalCode'), r.get('cityName')) for r in rows[:4]]}")
    st, d = postal({"countryCode": "CN", "city": "上海", "limit": 20})
    rows = (d or {}).get("data") or []
    ok = st == 200 and any(r.get("postalCode") == "200000" for r in rows) and all(r.get("provinceName") == "上海市" for r in rows)
    record(PASS if ok else FAIL, "C5 CN+city=上海 → 200000 等（全部上海市）",
           f"n={len(rows)}, sample={[(r.get('postalCode'), r.get('cityName')) for r in rows[:3]]}")
    st, d = postal({"countryCode": "CN", "city": "北京", "limit": 1})
    rows = (d or {}).get("data") or []
    record(PASS if st == 200 and len(rows) == 1 else FAIL, "C6 limit=1 生效", f"n={len(rows)}")

    # C3 区划节点（L2/L4/L5 继承）
    st, d = postal({"countryCode": "CN", "regionId": dx["id"], "limit": 10})
    rows = (d or {}).get("data") or []
    ok = st == 200 and any(r.get("postalCode") == "102600" and r.get("regionId") == dx["id"] for r in rows)
    record(PASS if ok else FAIL, f"C7 CN regionId=大兴区({dx['id']}) → 102600", f"rows={[(r.get('postalCode'), r.get('cityName')) for r in rows[:3]]}")
    st, d = postal({"countryCode": "CN", "regionId": xf["id"], "limit": 10})
    rows = (d or {}).get("data") or []
    ok = st == 200 and any(r.get("postalCode") == "102600" for r in rows)
    record(PASS if ok else FAIL, f"C8 CN regionId=兴丰街道(L5,{xf['id']}) → 继承父 L4 大兴区 102600", f"rows={[(r.get('postalCode'), r.get('cityName')) for r in rows[:3]]}")
    st, d = postal({"countryCode": "CN", "regionId": cf["id"], "limit": 10})
    rows = (d or {}).get("data") or []
    ok = st == 200 and any(r.get("postalCode") == "231100" for r in rows)
    record(PASS if ok else FAIL, f"C9 CN regionId=长丰县({cf['id']}) → 231100", f"rows={[(r.get('postalCode'), r.get('cityName')) for r in rows[:3]]}")
    st, d = postal({"countryCode": "CN", "regionId": sh["id"], "limit": 10})
    rows = (d or {}).get("data") or []
    ok = st == 200 and any(r.get("postalCode") == "231100" for r in rows)
    record(PASS if ok else FAIL, f"C10 CN regionId=水湖镇(L5,{sh['id']}) → 继承父 L4 长丰县 231100", f"rows={[(r.get('postalCode'), r.get('cityName')) for r in rows[:3]]}")
    st, d = postal({"countryCode": "CN", "regionId": bj["id"], "limit": 20})
    rows = (d or {}).get("data") or []
    ok = st == 200 and any(r.get("postalCode") == "100000" for r in rows)
    record(PASS if ok else FAIL, f"C11 CN regionId=北京市(L2,{bj['id']}) → 含 100000", f"n={len(rows)}, sample={[(r.get('postalCode'), r.get('cityName')) for r in rows[:3]]}")
    st, d = postal({"countryCode": "CN", "regionId": ah["id"], "limit": 20})
    rows = (d or {}).get("data") or []
    ok = st == 200 and len(rows) > 0 and all(r.get("provinceName") == "安徽省" for r in rows)
    record(PASS if ok else FAIL, f"C12 CN regionId=安徽省(L2,{ah['id']}) → 全省邮编（省级兜底）", f"n={len(rows)}, sample={[(r.get('postalCode'), r.get('cityName')) for r in rows[:3]]}")
    # 东城区：GeoNames CN 未收录该区（已知缺口，仅记录 INFO，不判失败）
    st, d = postal({"countryCode": "CN", "regionId": dc["id"], "limit": 5})
    rows = (d or {}).get("data") or []
    record(INFO, f"C13 已知缺口核对：CN regionId=东城区({dc['id']}) 当前返回 {len(rows)} 条",
           "GeoNames CN 无东城区记录，属已记录源缺口（见中国报告 §5.2）；不编造")

    # C14 其他官方源/国（回归）
    st, d = postal({"countryCode": "VN", "city": "Ba Đình", "limit": 5})
    rows = (d or {}).get("data") or []
    ok = st == 200 and any(r.get("postalCode") == "11120" for r in rows)
    record(PASS if ok else FAIL, "C14 VN+city=Ba Đình → 11120 等", f"rows={[(r.get('postalCode'), r.get('cityName')) for r in rows[:3]]}")
    st, d = postal({"countryCode": "US", "city": "New York", "limit": 5})
    rows = (d or {}).get("data") or []
    ok = st == 200 and any(r.get("postalCode") == "10001" for r in rows) and all(re.fullmatch(r"\d{5}", r.get("postalCode") or "") for r in rows)
    record(PASS if ok else FAIL, "C15 US+city=New York → 10001 等", f"rows={[(r.get('postalCode'), r.get('cityName')) for r in rows[:3]]}")
    st, d = postal({"countryCode": "JP", "city": "千代田区", "limit": 5})
    rows = (d or {}).get("data") or []
    ok = st == 200 and any(r.get("postalCode") == "1000000" for r in rows)
    record(PASS if ok else FAIL, "C16 JP+city=千代田区 → 1000000 等（官方 KEN_ALL）", f"rows={[(r.get('postalCode'), r.get('cityName')) for r in rows[:3]]}")
    st, d = postal({"countryCode": "JP", "regionId": holiday["id"], "limit": 5})
    rows = (d or {}).get("data") or []
    ok = st == 200 and any(r.get("postalCode") == "1020072" for r in rows)
    record(PASS if ok else FAIL, f"C17 JP regionId=飯田橋({holiday['id']}) → 1020072", f"rows={[(r.get('postalCode'), r.get('cityName')) for r in rows[:3]]}")
    st, d = postal({"countryCode": "BR", "city": "São Paulo", "limit": 5})
    rows = (d or {}).get("data") or []
    ok = st == 200 and any(r.get("postalCode") == "01000-000" for r in rows)
    record(PASS if ok else FAIL, "C18 BR+city=São Paulo → 01000-000 等", f"rows={[(r.get('postalCode'), r.get('cityName')) for r in rows[:3]]}")

    # C19 参数/错误边界
    checks = []
    st, d = postal({"countryCode": "CN"})
    checks.append(("缺 city 与 regionId → 40000", d.get("code") == 40000))
    st, d = postal({"countryCode": "CN", "city": "不存在城市xyz"})
    checks.append(("未知城市 → code=0 且空列表", d.get("code") == 0 and (d.get("data") or []) == []))
    st, d = postal({"countryCode": "CN", "city": "北京", "limit": 0})
    checks.append(("limit=0 → 40000", d.get("code") == 40000))
    st, d = postal({"countryCode": "CN", "city": "北京", "limit": 101})
    checks.append(("limit=101 → 40000", d.get("code") == 40000))
    st, d = postal({"countryCode": "VN", "regionId": 30155764})
    checks.append(("跨国 regionId → 40003", d.get("code") == 40003))
    st, d = postal({"countryCode": "ZZ", "city": "x"})
    checks.append(("未知国家 ZZ → 非 0（40000/40002）", d.get("code") in (40000, 40002)))
    bad = [name for name, ok in checks if not ok]
    record(PASS if not bad else FAIL, "C19 参数/错误边界（6 例）", "全部符合" if not bad else f"异常: {bad}")

    # ---------------- D. 回归 ----------------
    st, d = c.get("/api/geo/v1/geocode/reverse", {"lat": 21.0314718, "lon": 105.8407847, "lang": "zh"})
    x = (d or {}).get("data") or {}
    ok = st == 200 and d.get("code") == 0 and x.get("postcode") == "11508" and (x.get("address") or {}).get("postcode") == "11508"
    record(PASS if ok else FAIL, "D1 回归 VN 反查 21.0314718,105.8407847 → 11508（address.postcode 同）",
           f"class={x.get('class')}, display={x.get('display_name')}, postcode={x.get('postcode')}")
    st, d = c.get("/api/geo/v1/geocode/reverse", {"lat": 39.9087, "lon": 116.3975, "lang": "zh", "countryCode": "CN"})
    x = (d or {}).get("data") or {}
    addr = x.get("address") or {}
    ok = st == 200 and d.get("code") == 0 and x.get("class") == "local" and "东城区" in (x.get("display_name") or "") and addr.get("county") == "东城区"
    record(PASS if ok else FAIL, "D2 回归 CN 反查（countryCode=CN）→ 中国/北京市/东城区", f"class={x.get('class')}, display={x.get('display_name')}, county={addr.get('county')}")
    st, d = c.get("/api/geo/v1/geocode/reverse", {"lat": 39.9087, "lon": 116.3975, "lang": "zh"})
    x = (d or {}).get("data") or {}
    ok = st == 200 and d.get("code") == 0 and x.get("class") == "local" and "北京市" in (x.get("display_name") or "")
    record(PASS if ok else FAIL, "D3 回归 CN 反查（不传 countryCode）→ 中国/北京市（市级）", f"class={x.get('class')}, display={x.get('display_name')}")

    # ---------------- E. 多国重点（VN / IN / ID / 欧洲） ----------------
    def rev(lat, lon, cc):
        st, d = c.get("/api/geo/v1/geocode/reverse",
                      {"lat": lat, "lon": lon, "lang": "zh", "countryCode": cc})
        x = (d or {}).get("data") or {}
        return st, (d or {}), x, (x.get("address") or {})

    def rev_ok(x, a, display_parts, postcode=None, cls=None):
        dn = x.get("display_name") or ""
        ok = (x.get("postcode") and a.get("postcode") == x.get("postcode")
              and all(p in dn for p in display_parts))
        if postcode is not None:
            ok = ok and x.get("postcode") == postcode
        if cls is not None:
            ok = ok and x.get("class") == cls
        return ok

    # E1 VN 反查（本库坐标）
    st, d, x, a = rev(21.0285, 105.8542, "VN")
    st2, d2, x2, a2 = rev(10.7769, 106.7009, "VN")
    ok = (st == 200 and d.get("code") == 0 and rev_ok(x, a, ["越南", "河内市"], "11018", "local")
          and st2 == 200 and rev_ok(x2, a2, ["越南", "胡志明市"], None, "local"))
    record(PASS if ok else FAIL, "E1 越南反查：Hà Nội → 11018 / Hồ Chí Minh → 本地路径+邮编",
           f"Hanoi={x.get('display_name')}|{x.get('postcode')}; HCMC={x2.get('display_name')}|{x2.get('postcode')}")

    # E2 IN 反查
    st, d, x, a = rev(28.6139, 77.2090, "IN")
    st2, d2, x2, a2 = rev(19.0760, 72.8777, "IN")
    st3, d3, x3, a3 = rev(12.9716, 77.5946, "IN")
    # 印度邮编来自 Nominatim 原始地址（城市内点位不同可能 560001/560027 等），断言 6 位且与 address 一致
    ok = (rev_ok(x, a, ["印度", "Delhi", "New Delhi"])
          and rev_ok(x2, a2, ["印度", "Maharashtra", "Mumbai"])
          and rev_ok(x3, a3, ["印度", "Karnataka"])
          and all(re.fullmatch(r"\d{6}", v.get("postcode") or "") is not None for v in (x, x2, x3)))
    record(PASS if ok else FAIL, "E2 印度反查：New Delhi / Mumbai / Bengaluru Karnataka（6 位邮编）",
           f"Delhi={x.get('postcode')}, Mumbai={x2.get('postcode')}, Bengaluru={x3.get('postcode')}")

    # E3 ID 反查
    st, d, x, a = rev(-6.2088, 106.8456, "ID")
    st2, d2, x2, a2 = rev(-8.6705, 115.2126, "ID")
    st3, d3, x3, a3 = rev(-7.2575, 112.7521, "ID")
    ok = (rev_ok(x, a, ["印度尼西亚", "Jakarta Selatan"], "12850")
          and rev_ok(x2, a2, ["印度尼西亚", "Bali", "Kota Denpasar"], "80114")
          and rev_ok(x3, a3, ["印度尼西亚", "Kota Surabaya"], "60136"))
    record(PASS if ok else FAIL, "E3 印尼反查：Jakarta Selatan 12850 / Denpasar 80114 / Surabaya 60136",
           f"Jakarta={x.get('display_name')}|{x.get('postcode')}; Denpasar={x2.get('postcode')}; Surabaya={x3.get('postcode')}")

    # E4 欧洲反查（法/德/西/英）
    rev_cases = [
        ("法国巴黎", 48.8566, 2.3522, "FR", ["法国", "Île-de-France", "Paris"], "75004"),
        ("法国里昂", 45.7640, 4.8357, "FR", ["法国", "Auvergne-Rhône-Alpes", "Rhône", "Lyon"], "69002"),
        ("法国马赛", 43.2965, 5.3698, "FR", ["法国", "Bouches-du-Rhône", "Marseille"], "13002"),
        ("德国柏林", 52.5200, 13.4050, "DE", ["德国", "Berlin"], "10178"),
        ("西班牙马德里", 40.4168, -3.7038, "ES", ["西班牙", "Madrid", "Madrid"], "28013"),
        ("英国伦敦", 51.5074, -0.1278, "GB", ["英国", "England", "Westminster"], "WC2N 5DU"),
        ("意大利罗马", 41.9028, 12.4964, "IT", ["意大利", "Roma"], "00184"),
        ("荷兰阿姆斯特丹", 52.3676, 4.9041, "NL", ["荷兰", "Noord-Holland", "Amsterdam"], "1011 RD"),
        ("波兰华沙", 52.2297, 21.0122, "PL", ["波兰", "województwo mazowieckie", "Warszawa"], "00-510"),
        ("奥地利维也纳", 48.2082, 16.3738, "AT", ["奥地利", "Wien", "Wien"], "1010"),
        ("瑞士苏黎世", 47.3769, 8.5417, "CH", ["瑞士", "Zürich", "Zürich"], "8001"),
    ]
    bad_rev = []
    for label, lat, lon, cc, parts, _pc in rev_cases:
        st, d, x, a = rev(lat, lon, cc)
        # 地点路径必须精确命中；邮编来自 Nominatim 原始点位（同城不同点位如 Warsaw 00-510/00-017 会变），
        # 断言非空且 address.postcode 与 postcode 一致；固定邮编语义由 E5~E10 本地库断言覆盖。
        if not (st == 200 and d.get("code") == 0 and rev_ok(x, a, parts)):
            bad_rev.append((label, x.get("display_name"), x.get("postcode")))
    record(PASS if not bad_rev else FAIL,
           f"E4 欧洲反查（{len(rev_cases)} 城市：法/德/西/英/意/荷/波/奥/瑞士；路径精确+邮编非空一致）",
           "全部命中路径+邮编" if not bad_rev else f"异常: {bad_rev}")

    # E5 印度城市邮编（admin2 优先）
    in_cases = [("Mumbai", "400001", "Mumbai"), ("New Delhi", "110001", "New Delhi"),
                ("Delhi", "110001", None), ("Bengaluru", "560001", "Bengaluru"),
                ("Chennai", "600001", "Chennai"), ("Kolkata", "700001", "Kolkata")]
    bad = []
    for city, code, a2 in in_cases:
        st, d = c.get("/api/geo/v1/postal-codes", {"countryCode": "IN", "city": city, "limit": 10})
        rows = (d or {}).get("data") or []
        hit = next((r for r in rows if r.get("postalCode") == code), None)
        if not (st == 200 and d.get("code") == 0 and hit is not None and (a2 is None or hit.get("admin2Name") == a2)):
            bad.append((city, code, [(r.get("postalCode"), r.get("admin2Name")) for r in rows[:2]]))
    record(PASS if not bad else FAIL, f"E5 印度城市邮编（admin2：{len(in_cases)} 城）",
           "Mumbai/New Delhi/Delhi/Bengaluru/Chennai/Kolkata 全部命中" if not bad else f"异常: {bad}")

    # E6 印尼城市邮编（admin2 优先：Kota/Kabupaten）
    id_cases = [("Jakarta", "10110", None), ("Jakarta Selatan", "12110", "Kota Administrasi Jakarta Selatan"),
                ("Bandung", "40111", "Kota Bandung"), ("Surabaya", "60111", "Kota Surabaya"),
                ("Denpasar", "80111", "Kota Denpasar"), ("Medan", "20111", "Kota Medan"),
                ("Bali", "80111", None), ("Badung", "80351", "Kabupaten Badung"),
                ("Yogyakarta", "55111", "Kota Yogyakarta")]
    bad = []
    for city, code, a2 in id_cases:
        st, d = c.get("/api/geo/v1/postal-codes", {"countryCode": "ID", "city": city, "limit": 10})
        rows = (d or {}).get("data") or []
        hit = next((r for r in rows if r.get("postalCode") == code), None)
        if not (st == 200 and d.get("code") == 0 and hit is not None and (a2 is None or hit.get("admin2Name") == a2)):
            bad.append((city, code, [(r.get("postalCode"), r.get("admin2Name")) for r in rows[:2]]))
    record(PASS if not bad else FAIL, f"E6 印尼城市邮编（admin2：{len(id_cases)} 城/县）",
           "Jakarta/Jakarta Selatan/Bandung/Surabaya/Denpasar/Medan/Bali/Badung/Yogyakarta 全部命中" if not bad else f"异常: {bad}")

    # E7 欧洲城市邮编
    eu_cases = [("DE", "Berlin", "10115"), ("DE", "München", "80331"), ("FR", "Paris", "75000"),
                ("FR", "Marseille", "13000"), ("GB", "London", "E1W"), ("IT", "Roma", "00118"),
                ("ES", "Madrid", "28001"), ("ES", "Barcelona", "08001"), ("NL", "Amsterdam", "1011"),
                ("PL", "Warszawa", "00-002"), ("CH", "Zürich", "8000"), ("AT", "Wien", "1000"),
                ("BE", "Bruxelles", "1000"), ("PT", "Lisboa", "1000-001"), ("SE", "Stockholm", "100 04"),
                ("DK", "København", "0900"), ("FI", "Helsinki", "00002"), ("NO", "Oslo", "0001"),
                ("CZ", "Praha", "103 00"), ("RO", "București", "020122")]
    bad = []
    for cc, city, code in eu_cases:
        st, d = c.get("/api/geo/v1/postal-codes", {"countryCode": cc, "city": city, "limit": 10})
        rows = (d or {}).get("data") or []
        if not (st == 200 and d.get("code") == 0 and any(r.get("postalCode") == code for r in rows)):
            bad.append((cc, city, code, [r.get("postalCode") for r in rows[:2]]))
    record(PASS if not bad else FAIL, f"E7 欧洲城市邮编（{len(eu_cases)} 国 20 城）",
           "全部命中（含 ES Madrid 28001 同省优先）" if not bad else f"异常: {bad}")
    # E7 已知/数据特性：ES Madrid 首条应为 28001；NL Rotterdam 含 3011（首条 2761 为 GeoNames 数据特性）
    st, d = c.get("/api/geo/v1/postal-codes", {"countryCode": "ES", "city": "Madrid", "limit": 3})
    rows = (d or {}).get("data") or []
    record(PASS if rows and rows[0].get("postalCode") == "28001" else FAIL,
           "E7b 西班牙 Madrid 同省优先：首条 = 28001", f"rows={[(r.get('postalCode'), r.get('cityName')) for r in rows[:3]]}")
    st, d = c.get("/api/geo/v1/postal-codes", {"countryCode": "NL", "city": "Rotterdam", "limit": 5})
    rows = (d or {}).get("data") or []
    record(PASS if any(r.get("postalCode") == "3011" for r in rows) else FAIL,
           "E7c 荷兰 Rotterdam 含 3011（首条 2761 为 GeoNames 数据特性，不硬凑）",
           f"rows={[(r.get('postalCode'), r.get('cityName')) for r in rows[:5]]}")
    # 已知缺口 INFO：GR 无邮编源；英文旧称 Munich 非 GeoNames 本地名（应查 München）
    st, d = c.get("/api/geo/v1/postal-codes", {"countryCode": "GR", "city": "Athina", "limit": 5})
    record(INFO, "E7d 已知缺口：GR Athina 邮编返回 0 条（GeoNames 无希腊数据，未硬凑）",
           f"rows={len((d or {}).get('data') or [])}")
    st, d = c.get("/api/geo/v1/postal-codes", {"countryCode": "DE", "city": "Munich", "limit": 5})
    record(INFO, "E7e 本地名核对：DE city=Munich 返回 0（GeoNames 用 München；未造英文别名）",
           f"rows={len((d or {}).get('data') or [])}")

    # E8 区划节点 × 邮编（FR/ID/IN/DE/GB）
    def region_lookup(cc, kw, pick):
        st, d = c.get("/api/geo/v1/regions/search", {"countryCode": cc, "keyword": kw, "limit": 10})
        rows = (d or {}).get("data") or []
        return pick(rows)

    fr_paris = region_lookup("FR", "Paris", lambda rs: next((r for r in rs if r.get("level") == 3 and r.get("name") == "Paris"
                                                              and "Île-de-France" in (r.get("fullPathName") or "")), None))
    id_denpasar = region_lookup("ID", "Denpasar", lambda rs: next((r for r in rs if "Kota Denpasar" in (r.get("fullPathName") or "")), None))
    id_surabaya = region_lookup("ID", "Surabaya", lambda rs: next((r for r in rs if r.get("name") == "Kota Surabaya"), None))
    in_mumbai = region_lookup("IN", "Mumbai", lambda rs: next((r for r in rs if r.get("name") == "Mumbai" and r.get("level") == 3), None))
    de_berlin = region_lookup("DE", "Berlin", lambda rs: next((r for r in rs if r.get("level") == 2 and r.get("name") == "Berlin"), None))
    gb_west = region_lookup("GB", "Westminster", lambda rs: next((r for r in rs if r.get("level") == 3 and r.get("name") == "Westminster"), None))
    checks = []
    for label, cc, node, expect in [
            ("FR Paris L3", "FR", fr_paris, "75000"), ("ID Denpasar L4", "ID", id_denpasar, None),
            ("ID Surabaya L3", "ID", id_surabaya, "60261"), ("IN Mumbai L3", "IN", in_mumbai, "400001"),
            ("DE Berlin L2", "DE", de_berlin, None), ("GB Westminster L3", "GB", gb_west, "SW1")]:
        if node is None:
            checks.append((label, "region-not-found", None))
            continue
        st, d = c.get("/api/geo/v1/postal-codes", {"countryCode": cc, "regionId": node["id"], "limit": 100})
        rows = (d or {}).get("data") or []
        ok = st == 200 and d.get("code") == 0 and len(rows) > 0
        if expect:
            ok = ok and any(r.get("postalCode") == expect for r in rows)
        if label == "DE Berlin L2":
            ok = ok and all(r.get("provinceName") == "Land Berlin" for r in rows)
        checks.append((label, len(rows), ok))
    bad = [x for x in checks if x[2] is not True]
    record(PASS if not bad else FAIL, "E8 区划节点×邮编：FR/ID/IN/DE/GB（含 Berlin L2 省名包含兜底）",
           f"checks={checks}" if not bad else f"异常: {bad}")

    # E9 区域搜索多国（含 ID Kota 前缀词边界兜底）
    # name=None 表示只要求路径包含 path_part（ID Denpasar 前缀命中 Denpasar Selatan 等 L4 分区，属正常）
    searches = [("FR", "Paris", "Paris", "Île-de-France"), ("ID", "Surabaya", "Kota Surabaya", None),
                ("ID", "Denpasar", None, "Kota Denpasar"), ("IN", "Mumbai", "Mumbai", "Maharashtra")]
    bad = []
    for cc, kw, name, path_part in searches:
        st, d = c.get("/api/geo/v1/regions/search", {"countryCode": cc, "keyword": kw, "limit": 10})
        rows = (d or {}).get("data") or []
        hit = next((r for r in rows
                    if (name is None or r.get("name") == name)
                    and (path_part is None or path_part in (r.get("fullPathName") or ""))), None)
        if hit is None:
            bad.append((cc, kw, [(r.get("name"), r.get("fullPathName")) for r in rows[:2]]))
    record(PASS if not bad else FAIL, "E9 多国区域搜索：FR Paris / ID Surabaya·Denpasar / IN Mumbai",
           "全部命中（ID 前缀无结果时词边界兜底）" if not bad else f"异常: {bad}")

    # E10 多国 IP 定位（IP→经纬度→详细地址+邮编）
    ip_cases = [
        ("203.113.131.1", "VN", ["越南", "河内"], r"\d{5}", "11508"),
        ("122.160.0.1", "IN", ["印度", "New Delhi"], r"\d{6}", "110020"),
        ("36.66.0.1", "ID", ["印度尼西亚", "Jakarta", "Gambir"], r"\d{5}", "10110"),
        ("85.214.0.1", "DE", ["Berlin"], r"\d{5}", "10587"),
        ("90.0.0.1", "FR", ["Beauvais"], r"\d{5}", "60000"),
        ("212.58.244.1", "GB", ["Westminster"], r"^[A-Z0-9 ]{3,8}$", "W1B"),
        ("82.85.0.1", "IT", ["Milano"], r"\d{5}", "20121"),
        ("80.58.0.1", "ES", ["Madrid"], r"\d{5}", "28050"),
        ("145.0.0.1", "NL", ["Utrecht"], r"^\d{4}", "3511"),
        ("83.1.0.1", "PL", ["Warszawa"], r"^\d{2}-\d{3}$", "03-808"),
    ]
    bad = []
    for ip, cc, parts, pat, exact_pc in ip_cases:
        st, d = c.get("/api/geo/v1/geocode/ip", {"ip": ip, "lang": "zh"})
        x = (d or {}).get("data") or {}
        a = x.get("address") or {}
        dn = x.get("displayName") or ""
        pc = x.get("postalCode") or ""
        ok = (st == 200 and d.get("code") == 0 and x.get("countryCode") == cc
              and all(p in dn for p in parts)
              and re.fullmatch(pat, pc) is not None
              and a.get("postcode") == pc
              and (exact_pc is None or pc == exact_pc)
              and bool(x.get("displayName")) and bool(x.get("source")))
        if not ok:
            bad.append((ip, cc, x.get("countryCode"), dn, pc, a.get("postcode")))
    record(PASS if not bad else FAIL, f"E10 多国 IP→详细地址+邮编（VN/IN/ID/DE/FR/GB/IT/ES/NL/PL 共 {len(ip_cases)} 个）",
           "10/10 国家/路径/邮编匹配" if not bad else f"异常: {bad}")

    # ---------------- 汇总 ----------------
    print("-" * 78)
    print(f"SUMMARY pass={len(PASS)} fail={len(FAIL)} warn={len(WARN)} info={len(INFO)} total={len(PASS)+len(FAIL)+len(WARN)+len(INFO)}", flush=True)
    if FAIL:
        print("FAILED: " + "; ".join(n for n, _ in FAIL), flush=True)
    return 1 if FAIL else 0


if __name__ == "__main__":
    sys.exit(main())
