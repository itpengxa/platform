package com.caopan.platform.geo.cache;

import java.time.Duration;

/**
 * 行政区划三级缓存的 Key 拼装与 L2 TTL 文档常量（GEO-001）。
 * <p>Key 不含 lang，保证同一原始数据多语言共享缓存。
 * 实际 TTL 以 {@link GeoCacheProperties} 为准（可叠加抖动）。</p>
 */
public final class GeoCacheKeys {

    /** 缓存键统一前缀 */
    public static final String PREFIX = "platform:geo:";

    /** 地理数据键模式（不含限流 rl / 鉴权） */
    public static final String PATTERN_COUNTRIES = PREFIX + "countries*";
    public static final String PATTERN_CHILDREN = PREFIX + "children:*";
    public static final String PATTERN_PATH = PREFIX + "path:*";
    public static final String PATTERN_REGION = PREFIX + "region:*";
    public static final String PATTERN_TREE = PREFIX + "tree:*";
    public static final String PATTERN_REVERSE = PREFIX + "rev:*";
    /** 邮政编码查询键模式（GEO-003） */
    public static final String PATTERN_POSTAL = PREFIX + "postal:*";
    /** 关键词前缀搜索键模式（GEO-004：短 TTL 缓存，按国家+层级+条数+关键词） */
    public static final String PATTERN_SEARCH = PREFIX + "search:*";
    /** IP 定位结果缓存键模式（GEO-004 高保：IP → 经纬度/详细地址/邮编） */
    public static final String PATTERN_IP = PREFIX + "ip:*";

    /** 全量数据清理用的白名单前缀模式（严禁 platform:geo:* 一把梭） */
    public static final java.util.List<String> DATA_CLEAR_PATTERNS = java.util.List.of(
            PATTERN_COUNTRIES, PATTERN_CHILDREN, PATTERN_PATH, PATTERN_REGION, PATTERN_TREE, PATTERN_REVERSE,
            PATTERN_POSTAL, PATTERN_SEARCH, PATTERN_IP);

    /** 业务键目录（变量名 / 模板 / 参数），供管理端下拉。 */
    public static java.util.List<java.util.Map<String, Object>> catalog() {
        return GeoCacheKeyType.catalog();
    }

    /** L1 Caffeine 默认过期（由 CacheConfig 配置；此处作文档常量） */
    public static final Duration L1_TTL = Duration.ofMinutes(10);
    /** 国家列表 L2 TTL */
    public static final Duration L2_COUNTRIES_TTL = Duration.ofHours(24);
    /** 子级列表 L2 TTL */
    public static final Duration L2_CHILDREN_TTL = Duration.ofHours(24);
    /** 祖先链 L2 TTL */
    public static final Duration L2_PATH_TTL = Duration.ofHours(24);
    /** 子树 L2 TTL（相对更短，防大对象脏读） */
    public static final Duration L2_TREE_TTL = Duration.ofHours(12);
    /** 经纬度反查短缓存 TTL（约 10m 网格） */
    public static final Duration L2_REVERSE_TTL = Duration.ofSeconds(120);
    /** 邮政编码查询 L2 TTL（离线 ETL 后清缓存；按国家/城市粒度） */
    public static final Duration L2_POSTAL_TTL = Duration.ofHours(24);
    /** 搜索短缓存 TTL（2 分钟；写操作后按国家清 search:*，降低 10M 表重复 UNION 查询压力） */
    public static final Duration L2_SEARCH_TTL = Duration.ofMinutes(2);
    /** IP 定位结果 L2 TTL（30 分钟；IP 归属变化慢，降低外部供应商调用量） */
    public static final Duration L2_IP_TTL = Duration.ofMinutes(30);

    /** 工具类，禁止实例化 */
    private GeoCacheKeys() {
    }

    /**
     * 国家列表缓存键。
     *
     * @param keyword 关键词，可空
     * @return Redis/Caffeine key
     */
    public static String countries(String keyword) {
        String kw = keyword == null ? "" : keyword;
        return PREFIX + "countries:" + kw;
    }

    /**
     * 子级列表缓存键。
     *
     * @param parentId 父节点 ID
     * @return Redis/Caffeine key
     */
    public static String children(Long parentId) {
        return PREFIX + "children:" + parentId;
    }

    /**
     * 祖先链缓存键。
     *
     * @param id 区划 ID
     * @return Redis/Caffeine key
     */
    public static String path(Long id) {
        return PREFIX + "path:" + id;
    }

    /**
     * 单节点缓存键。
     *
     * @param id 区划 ID
     * @return Redis/Caffeine key
     */
    public static String region(Long id) {
        return PREFIX + "region:" + id;
    }

    /**
     * 行政区划树缓存键。
     *
     * @param countryCode 国家 ISO2
     * @param rootId      根节点，可空
     * @param depth       深度，可空
     * @return Redis/Caffeine key
     */
    public static String tree(String countryCode, Long rootId, Integer depth) {
        long rid = rootId == null ? 0L : rootId;
        int d = depth == null ? 0 : depth;
        return PREFIX + "tree:" + countryCode + ":" + rid + ":" + d;
    }

    /**
     * 某国树缓存 SCAN 模式。
     */
    public static String treeCountryPattern(String countryCode) {
        String cc = countryCode == null ? "" : countryCode.trim().toUpperCase();
        return PREFIX + "tree:" + cc + ":*";
    }

    /**
     * 经纬度反查短缓存键：坐标量化到约 10m 网格。
     *
     * @param gridLat     纬度网格
     * @param gridLon     经度网格
     * @param countryCode ISO2 或空
     * @param lang        语言或空
     */
    public static String reverse(long gridLat, long gridLon, String countryCode, String lang) {
        String cc = countryCode == null || countryCode.isBlank() ? "-" : countryCode.trim().toUpperCase();
        String lg = lang == null || lang.isBlank() ? "-" : lang.trim().toLowerCase();
        return PREFIX + "rev:" + cc + ":" + gridLat + ":" + gridLon + ":" + lg;
    }

    /**
     * 约 10m 网格量化（1°≈111km → 10m≈9.0e-5°）。
     */
    public static long[] reverseGrid(double lat, double lon) {
        final double cell = 0.00009d;
        long gLat = Math.round(lat / cell);
        double cos = Math.cos(Math.toRadians(lat));
        double lonCell = cell / Math.max(0.2d, Math.abs(cos));
        long gLon = Math.round(lon / lonCell);
        return new long[]{gLat, gLon};
    }

    /**
     * 是否为地理数据缓存键（排除限流等）。
     */
    public static boolean isGeoDataKey(String key) {
        if (key == null || !key.startsWith(PREFIX)) {
            return false;
        }
        String rest = key.substring(PREFIX.length());
        if (rest.startsWith("rl:")) {
            return false;
        }
        return rest.startsWith("countries")
                || rest.startsWith("children:")
                || rest.startsWith("path:")
                || rest.startsWith("region:")
                || rest.startsWith("tree:")
                || rest.startsWith("rev:")
                || rest.startsWith("postal:")
                || rest.startsWith("search:")
                || rest.startsWith("ip:");
    }

    /**
     * 邮编查询缓存键：国家 + 归一化城市名 + 条数上限。
     *
     * @param countryCode 国家 ISO2（大写）
     * @param cityNorm    归一化城市名（主键）
     * @param cityAlt     归一化备选键（可空，如去尾部 city 的键）
     * @param limit       条数上限
     * @return Redis/Caffeine key
     */
    public static String postalCity(String countryCode, String cityNorm, String cityAlt, int limit) {
        String alt = (cityAlt == null || cityAlt.isEmpty()) ? "-" : cityAlt;
        return PREFIX + "postal:city:" + countryCode + ":" + cityNorm + ":" + alt + ":" + limit;
    }

    /**
     * 邮编查询缓存键：按基层区划节点（VN L3 坊/社）。
     *
     * @param countryCode 国家 ISO2（大写）
     * @param regionId    区划节点 ID
     * @param limit       条数上限
     * @return Redis/Caffeine key
     */
    public static String postalRegion(String countryCode, long regionId, int limit) {
        return PREFIX + "postal:region:" + countryCode + ":" + regionId + ":" + limit;
    }

    /**
     * 邮编查询缓存键：按区划子树聚合（L3 聚合 L4 子节点、L2 聚合后代；GEO-004 补全口径）。
     *
     * @param countryCode 国家 ISO2（大写）
     * @param regionId    区划节点 ID
     * @param limit       条数上限
     * @return Redis/Caffeine key
     */
    public static String postalSubtree(String countryCode, long regionId, int limit) {
        return PREFIX + "postal:subtree:" + countryCode + ":" + regionId + ":" + limit;
    }

    /**
     * IP 定位结果缓存键（GEO-004 高保功能）。
     *
     * @param ip   归一化公网 IP（IPv4 或小写 IPv6）
     * @param lang 语言偏好（local/en/zh 或空）
     * @return Redis/Caffeine key
     */
    public static String ip(String ip, String lang) {
        String lg = lang == null || lang.isBlank() ? "local" : lang.trim().toLowerCase();
        return PREFIX + "ip:" + ip + ":" + lg;
    }

    /**
     * 邮编查询缓存键：按省级区划节点（VN L2 省/直辖市）。
     *
     * @param countryCode      国家 ISO2（大写）
     * @param provinceRegionId 省级区划节点 ID
     * @param limit            条数上限
     * @return Redis/Caffeine key
     */
    public static String postalProvince(String countryCode, long provinceRegionId, int limit) {
        return PREFIX + "postal:province:" + countryCode + ":" + provinceRegionId + ":" + limit;
    }

    /**
     * 邮编查询缓存键：按省级名称（非 VN 国家 L2 节点回退用，避免省名与同名城市混淆）。
     *
     * @param countryCode  国家 ISO2（大写）
     * @param provinceNorm 归一化省/州名
     * @param limit        条数上限
     * @return Redis/Caffeine key
     */
    public static String postalProvinceName(String countryCode, String provinceNorm, int limit) {
        return PREFIX + "postal:province-name:" + countryCode + ":" + provinceNorm + ":" + limit;
    }

    /**
     * 邮编查询缓存键：仅国家维度（L1 节点）。
     *
     * @param countryCode 国家 ISO2（大写）
     * @param limit       条数上限
     * @return Redis/Caffeine key
     */
    public static String postalCountry(String countryCode, int limit) {
        return PREFIX + "postal:country:" + countryCode + ":" + limit;
    }

    /**
     * 某国邮编缓存键 SCAN 模式（国家维度清理）。
     *
     * @param countryCode 国家 ISO2
     * @return Redis MATCH 模式，如 {@code platform:geo:postal:*:VN:*}
     */
    public static String postalCountryPattern(String countryCode) {
        String cc = countryCode == null ? "" : countryCode.trim().toUpperCase();
        return PREFIX + "postal:*:" + cc + ":*";
    }

    /**
     * 关键词搜索缓存键：国家 + 层级 + 条数 + 关键词。
     *
     * @param countryCode 国家 ISO2（大写）
     * @param level       层级过滤，可空
     * @param keyword     关键词（trim 后）
     * @param limit       条数上限
     * @return Redis/Caffeine key
     */
    public static String search(String countryCode, Integer level, String keyword, int limit) {
        String lv = level == null ? "-" : String.valueOf(level);
        String kw = keyword == null ? "" : keyword.trim();
        return PREFIX + "search:" + countryCode + ":" + lv + ":" + limit + ":" + kw;
    }

    /**
     * 某国搜索缓存键 SCAN 模式（写操作后清理）。
     *
     * @param countryCode 国家 ISO2
     * @return Redis MATCH 模式，如 {@code platform:geo:search:VN:*}
     */
    public static String searchCountryPattern(String countryCode) {
        String cc = countryCode == null ? "" : countryCode.trim().toUpperCase();
        return PREFIX + "search:" + cc + ":*";
    }
}
