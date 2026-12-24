package com.caopan.platform.geo.cache;

import com.caopan.platform.geo.service.support.PostalCodeNormalizer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 地理数据缓存业务键枚举（统一管理变量名 / 模板 / SCAN 模式）。
 */
public enum GeoCacheKeyType {

    COUNTRIES(
            "countries",
            "国家列表",
            "platform:geo:countries:{keyword}",
            "platform:geo:countries*",
            List.of(new Param("keyword", "关键词(可空)", false))
    ),
    CHILDREN(
            "children",
            "子级列表",
            "platform:geo:children:{parentId}",
            "platform:geo:children:*",
            List.of(new Param("parentId", "父节点 ID", true))
    ),
    PATH(
            "path",
            "祖先链",
            "platform:geo:path:{id}",
            "platform:geo:path:*",
            List.of(new Param("id", "区划 ID", true))
    ),
    REGION(
            "region",
            "区划节点",
            "platform:geo:region:{id}",
            "platform:geo:region:*",
            List.of(new Param("id", "区划 ID", true))
    ),
    TREE(
            "tree",
            "行政区划树",
            "platform:geo:tree:{countryCode}:{rootId}:{depth}",
            "platform:geo:tree:*",
            List.of(
                    new Param("countryCode", "国家 ISO2", true),
                    new Param("rootId", "根节点 ID(可空→0)", false),
                    new Param("depth", "深度(可空→0)", false)
            )
    ),
    REVERSE(
            "rev",
            "经纬度反查(10m网格)",
            "platform:geo:rev:{countryCode}:{gridLat}:{gridLon}:{lang}",
            "platform:geo:rev:*",
            List.of(
                    new Param("countryCode", "国家 ISO2(可空→-)", false),
                    new Param("gridLat", "纬度网格", true),
                    new Param("gridLon", "经度网格", true),
                    new Param("lang", "语言(可空→-)", false)
            )
    ),
    POSTAL(
            "postal",
            "邮编查询(国家+城市)",
            "platform:geo:postal:city:{countryCode}:{city}:{limit}",
            "platform:geo:postal:*",
            List.of(
                    new Param("countryCode", "国家 ISO2", true),
                    new Param("city", "城市/坊社名", true),
                    new Param("limit", "条数上限(可空→20)", false)
            )
    ),
    SEARCH(
            "search",
            "关键词搜索(短缓存)",
            "platform:geo:search:{countryCode}:{level}:{limit}:{keyword}",
            "platform:geo:search:*",
            List.of(
                    new Param("countryCode", "国家 ISO2", true),
                    new Param("keyword", "关键词(≥2，禁 %/_)", true),
                    new Param("level", "层级过滤(可空→-)", false),
                    new Param("limit", "条数上限(可空→20)", false)
            )
    ),
    IP(
            "ip",
            "IP 定位结果(30m)",
            "platform:geo:ip:{ip}:{lang}",
            "platform:geo:ip:*",
            List.of(
                    new Param("ip", "公网 IP 字面量", true),
                    new Param("lang", "语言(可空→local)", false)
            )
    );

    private final String code;
    private final String label;
    private final String template;
    private final String scanPattern;
    private final List<Param> params;

    GeoCacheKeyType(String code, String label, String template, String scanPattern, List<Param> params) {
        this.code = code;
        this.label = label;
        this.template = template;
        this.scanPattern = scanPattern;
        this.params = params;
    }

    public String getCode() {
        return code;
    }

    public String getLabel() {
        return label;
    }

    public String getTemplate() {
        return template;
    }

    public String getScanPattern() {
        return scanPattern;
    }

    public List<Param> getParams() {
        return params;
    }

    /**
     * 按参数拼装完整 Redis key。
     */
    public String buildKey(Map<String, String> input) {
        Map<String, String> p = input == null ? Map.of() : input;
        return switch (this) {
            case COUNTRIES -> GeoCacheKeys.countries(trimToNull(p.get("keyword")));
            case CHILDREN -> GeoCacheKeys.children(requirePositiveLong(p.get("parentId"), "parentId"));
            case PATH -> GeoCacheKeys.path(requirePositiveLong(p.get("id"), "id"));
            case REGION -> GeoCacheKeys.region(requirePositiveLong(p.get("id"), "id"));
            case TREE -> GeoCacheKeys.tree(
                    requireIso2(p.get("countryCode")),
                    parseOptionalLong(p.get("rootId")),
                    parseOptionalInt(p.get("depth")));
            case REVERSE -> GeoCacheKeys.reverse(
                    requireLong(p.get("gridLat"), "gridLat"),
                    requireLong(p.get("gridLon"), "gridLon"),
                    trimToNull(p.get("countryCode")),
                    trimToNull(p.get("lang")));
            case POSTAL -> buildPostalCityKey(p);
            case SEARCH -> buildSearchKey(p);
            case IP -> GeoCacheKeys.ip(requireText(p.get("ip"), "ip"), trimToNull(p.get("lang")));
        };
    }

    private static String buildSearchKey(Map<String, String> p) {
        String kw = trimToNull(p.get("keyword"));
        if (kw == null || kw.length() < 2 || kw.length() > 64
                || kw.indexOf('%') >= 0 || kw.indexOf('_') >= 0) {
            throw new IllegalArgumentException("keyword 非法");
        }
        Integer level = parseOptionalInt(p.get("level"));
        if (level != null && (level < 1 || level > 5)) {
            throw new IllegalArgumentException("level 范围 1~5");
        }
        int limit = resolvePostalLimit(p.get("limit"));
        return GeoCacheKeys.search(requireIso2(p.get("countryCode")), level, kw, limit);
    }

    private static String buildPostalCityKey(Map<String, String> p) {
        String city = trimToNull(p.get("city"));
        if (city == null) {
            throw new IllegalArgumentException("city 不能为空");
        }
        List<String> variants = PostalCodeNormalizer.queryVariants(city);
        if (variants.isEmpty()) {
            throw new IllegalArgumentException("city 归一化后为空");
        }
        String alt = variants.size() > 1 ? variants.get(1) : null;
        return GeoCacheKeys.postalCity(
                requireIso2(p.get("countryCode")),
                variants.get(0),
                alt,
                resolvePostalLimit(p.get("limit")));
    }

    private static int resolvePostalLimit(String raw) {
        String t = trimToNull(raw);
        if (t == null) {
            return 20;
        }
        int n = Integer.parseInt(t);
        if (n < 1 || n > 100) {
            throw new IllegalArgumentException("limit 范围 1~100");
        }
        return n;
    }

    public Map<String, Object> toView() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("name", name());
        m.put("label", label);
        m.put("template", template);
        m.put("scanPattern", scanPattern);
        m.put("variableName", "GeoCacheKeyType." + name());
        List<Map<String, Object>> paramViews = new ArrayList<>();
        for (Param param : params) {
            Map<String, Object> pv = new LinkedHashMap<>();
            pv.put("name", param.name());
            pv.put("label", param.label());
            pv.put("required", param.required());
            paramViews.add(pv);
        }
        m.put("params", paramViews);
        return m;
    }

    public static List<Map<String, Object>> catalog() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (GeoCacheKeyType t : values()) {
            list.add(t.toView());
        }
        return list;
    }

    public static GeoCacheKeyType fromCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String c = code.trim();
        for (GeoCacheKeyType t : values()) {
            if (t.code.equalsIgnoreCase(c) || t.name().equalsIgnoreCase(c)) {
                return t;
            }
        }
        return null;
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String requireText(String raw, String field) {
        String t = trimToNull(raw);
        if (t == null) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return t;
    }

    private static String requireIso2(String raw) {
        String cc = trimToNull(raw);
        if (cc == null || cc.length() != 2) {
            throw new IllegalArgumentException("countryCode 必须为 2 位 ISO2");
        }
        return cc.toUpperCase(Locale.ROOT);
    }

    private static Long requirePositiveLong(String raw, String field) {
        Long n = parseOptionalLong(raw);
        if (n == null || n <= 0) {
            throw new IllegalArgumentException(field + " 必须为正整数");
        }
        return n;
    }

    private static long requireLong(String raw, String field) {
        Long n = parseOptionalLong(raw);
        if (n == null) {
            throw new IllegalArgumentException(field + " 必须为整数");
        }
        return n;
    }

    private static Long parseOptionalLong(String raw) {
        String t = trimToNull(raw);
        if (t == null) {
            return null;
        }
        return Long.parseLong(t);
    }

    private static Integer parseOptionalInt(String raw) {
        String t = trimToNull(raw);
        if (t == null) {
            return null;
        }
        return Integer.parseInt(t);
    }

    public record Param(String name, String label, boolean required) {
    }
}
