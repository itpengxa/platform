package com.caopan.platform.api;

/**
 * 用户侧 GEO API 路径常量（契约单一来源，GEO-004）。
 * <p>Controller 映射、{@code GeoIpRateLimitFilter} 桶路由与 OpenAPI/测试均引用本类，避免硬编码字符串漂移。
 * {@code *_SUFFIX} 为相对路径（用于类级 {@code @RequestMapping(GEO_V1)} 下的方法映射），
 * 不带后缀的常量为完整路径（用于过滤器/文档/外部 SDK）。</p>
 */
public final class GeoApiPaths {

    private GeoApiPaths() {
    }

    /** 用户侧 GEO API 版本前缀 */
    public static final String GEO_V1 = "/api/geo/v1";

    public static final String COUNTRIES_SUFFIX = "/countries";
    public static final String REGIONS_CHILDREN_SUFFIX = "/regions/children";
    public static final String REGIONS_TREE_SUFFIX = "/regions/tree";
    public static final String REGIONS_SEARCH_SUFFIX = "/regions/search";
    public static final String REGIONS_PATH_SUFFIX = "/regions/{id}/path";
    public static final String POSTAL_CODES_SUFFIX = "/postal-codes";
    public static final String GEOCODE_REVERSE_SUFFIX = "/geocode/reverse";
    public static final String GEOCODE_IP_SUFFIX = "/geocode/ip";
    public static final String REPORT_MISSING_SUFFIX = "/report/missing";

    /** 完整路径（过滤器/文档/测试用） */
    public static final String COUNTRIES = GEO_V1 + COUNTRIES_SUFFIX;
    public static final String REGIONS_CHILDREN = GEO_V1 + REGIONS_CHILDREN_SUFFIX;
    public static final String REGIONS_TREE = GEO_V1 + REGIONS_TREE_SUFFIX;
    public static final String REGIONS_SEARCH = GEO_V1 + REGIONS_SEARCH_SUFFIX;
    public static final String POSTAL_CODES = GEO_V1 + POSTAL_CODES_SUFFIX;
    public static final String GEOCODE_REVERSE = GEO_V1 + GEOCODE_REVERSE_SUFFIX;
    public static final String GEOCODE_IP = GEO_V1 + GEOCODE_IP_SUFFIX;
    public static final String REPORT_MISSING = GEO_V1 + REPORT_MISSING_SUFFIX;

    /** 平台 Token 签发（无需鉴权，由限流过滤器单独覆盖） */
    public static final String TOKEN_ISSUE = "/api/platform/v1/auth/token/issue";

    /**
     * 判断 URI 是否属于用户侧 GEO API（路径边界安全：/api/geo/v1 与 /api/geo/v1/**，不匹配 /api/geo/v1abc）。
     *
     * @param uri 请求 URI
     * @return true 表示由 GEO 用户侧 API 处理
     */
    public static boolean isGeoApiUri(String uri) {
        if (uri == null) {
            return false;
        }
        return uri.equals(GEO_V1) || uri.startsWith(GEO_V1 + "/");
    }
}
