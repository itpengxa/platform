#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
高保功能本地自测（只读 HTTP；不写库）：
  A. 部署健康：/actuator/health、OpenAPI 51 paths、页面入口、CN 国家启用
  B. 功能一：IP → 经纬度 → 详细地址（必带邮编）  /api/geo/v1/geocode/ip
  C. 功能二：国家 + 城市 / 区划 → 邮政编码        /api/geo/v1/postal-codes
  D. 回归：VN 反查含邮编、CN 反查（含/不含 countryCode）、JP 邮编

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

    # ---------------- 汇总 ----------------
    print("-" * 78)
    print(f"SUMMARY pass={len(PASS)} fail={len(FAIL)} warn={len(WARN)} info={len(INFO)} total={len(PASS)+len(FAIL)+len(WARN)+len(INFO)}", flush=True)
    if FAIL:
        print("FAILED: " + "; ".join(n for n, _ in FAIL), flush=True)
    return 1 if FAIL else 0


if __name__ == "__main__":
    sys.exit(main())
