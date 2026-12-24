package com.caopan.platform.geo.report;

import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.geo.config.GeoIpProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * IP 定位客户端（GEO-004 高保功能）：把公网 IP 解析为经纬度 + 国家/省/市/邮编。
 * <p>可配置供应商（{@code platform.geo.ip.provider}）：</p>
 * <ul>
 *   <li>{@code ipinfo}（默认，HTTPS；{@code https://ipinfo.io/{ip}/json}，可选 token）</li>
 *   <li>{@code ip-api}（{@code http://ip-api.com/json/{ip}?fields=...}，免费 HTTP）</li>
 * </ul>
 * <p>安全：只接受合法公网 IP 字面量（拒绝私网/回环/链路本地/组播/保留段与主机名），
 * 不把任意输入拼进 URL；不跟随重定向；超时/上游异常转 {@link ErrorCode#IP_LOCATE_FAILED}。</p>
 * <p>说明：IP 定位为供应商估算（城市级），不等同于用户真实 GPS 位置；生产建议配置自有 key/SLA 并遵守供应商条款。</p>
 */
@Component
public class GeoIpClient {

    private static final Logger log = LoggerFactory.getLogger(GeoIpClient.class);
    private static final Pattern IPV4 = Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");
    private static final Pattern IPV6_CHARS = Pattern.compile("^[0-9a-fA-F:]+$");
    private static final String IP_API_FIELDS =
            "status,message,country,countryCode,regionName,region,city,zip,lat,lon,timezone,isp,org,as,query";

    private final GeoIpProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public GeoIpClient(GeoIpProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        int timeout = properties.effectiveTimeoutMs();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.min(timeout, 2000)))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * 查询 IP 定位（经纬度/国家/省/市/邮编）。
     *
     * @param ip 公网 IPv4/IPv6 字面量
     * @return 定位结果
     */
    public IpGeoResult lookup(String ip) {
        if (!properties.enabled()) {
            log.warn("ip geolocation disabled by platform.geo.ip.enabled=false");
            throw new BizException(ErrorCode.IP_LOCATE_FAILED);
        }
        String normalized = normalizeAndValidateIp(ip);
        String provider = properties.normalizedProvider();
        try {
            return lookupWith(provider, normalized);
        } catch (BizException e) {
            if (e.getCode() != ErrorCode.IP_LOCATE_FAILED.getCode() || !properties.fallbackEnabled()) {
                throw e;
            }
            String alt = properties.alternateProvider();
            if (alt == null) {
                throw e;
            }
            log.warn("ip geolocation primary failed, provider={}, ip={}; fallback to {}", provider, normalized, alt);
            try {
                return lookupWith(alt, normalized);
            } catch (BizException e2) {
                if (e2.getCode() == ErrorCode.IP_INVALID.getCode()) {
                    throw e2;
                }
                throw new BizException(ErrorCode.IP_LOCATE_FAILED);
            }
        }
    }

    private IpGeoResult lookupWith(String provider, String normalizedIp) {
        String prov = ("ipapi".equals(provider)) ? "ip-api" : provider;
        try {
            boolean apiStyle = "ip-api".equals(prov);
            JsonNode root = apiStyle ? fetchIpApi(normalizedIp, prov) : fetchIpInfo(normalizedIp, prov);
            return apiStyle ? parseIpApi(root, normalizedIp, prov) : parseIpInfo(root, normalizedIp);
        } catch (BizException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("ip geolocation interrupted, provider={}, ip={}", prov, normalizedIp);
            throw new BizException(ErrorCode.IP_LOCATE_FAILED);
        } catch (Exception e) {
            log.warn("ip geolocation failed, provider={}, ip={}, err={}", prov, normalizedIp, e.toString());
            throw new BizException(ErrorCode.IP_LOCATE_FAILED);
        }
    }

    private JsonNode fetchIpApi(String ip, String provider) throws Exception {
        String base = properties.baseUrlFor(provider);
        StringBuilder url = new StringBuilder(base).append(ip).append("?fields=").append(IP_API_FIELDS);
        // 仅在当前供应商即配置的主源时携带 key，避免主源失败回退时把 key 泄露给另一供应商
        if (isPrimary(provider) && StringUtils.hasText(properties.apiKey())) {
            url.append("&key=").append(URLEncoder.encode(properties.apiKey().trim(), StandardCharsets.UTF_8));
        }
        return send(url.toString(), provider);
    }

    private JsonNode fetchIpInfo(String ip, String provider) throws Exception {
        String base = properties.baseUrlFor(provider);
        StringBuilder url = new StringBuilder(base).append(ip).append("/json");
        if (isPrimary(provider) && StringUtils.hasText(properties.apiKey())) {
            url.append("?token=").append(URLEncoder.encode(properties.apiKey().trim(), StandardCharsets.UTF_8));
        }
        return send(url.toString(), "ipinfo");
    }

    private boolean isPrimary(String provider) {
        String configured = properties.normalizedProvider();
        return ("ipapi".equals(configured) ? "ip-api" : configured).equals(provider);
    }

    private JsonNode send(String url, String provider) throws Exception {
        int timeout = properties.effectiveTimeoutMs();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(timeout))
                .header("Accept", "application/json")
                .header("User-Agent", StringUtils.hasText(properties.userAgent())
                        ? properties.userAgent().trim() : "platform-geo/1.0")
                .GET()
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200 || !StringUtils.hasText(response.body())) {
            log.warn("ip geolocation upstream non-200, provider={}, status={}, body={}",
                    provider, response.statusCode(), truncate(response.body(), 160));
            throw new BizException(ErrorCode.IP_LOCATE_FAILED);
        }
        JsonNode root = objectMapper.readTree(response.body());
        if (root == null || root.isNull()) {
            throw new BizException(ErrorCode.IP_LOCATE_FAILED);
        }
        return root;
    }

    /** 解析 ip-api JSON（包级可见便于单测；不联网）。 */
    IpGeoResult parseIpApi(JsonNode root, String fallbackIp, String provider) {
        String status = root.path("status").asText("");
        if (!"success".equalsIgnoreCase(status)) {
            log.warn("ip-api lookup failed: status={}, message={}", status, root.path("message").asText(""));
            throw new BizException(ErrorCode.IP_LOCATE_FAILED);
        }
        Double lat = doubleOrNull(root, "lat");
        Double lon = doubleOrNull(root, "lon");
        requireCoords(lat, lon);
        String ip = textOrNull(root, "query");
        return new IpGeoResult(
                ip != null ? ip : fallbackIp,
                lat, lon,
                upperOrNull(textOrNull(root, "countryCode")),
                textOrNull(root, "country"),
                firstText(root, "regionName", "region"),
                textOrNull(root, "city"),
                textOrNull(root, "zip"),
                textOrNull(root, "timezone"),
                firstText(root, "isp", "org", "as"),
                provider,
                "IP geolocation by ip-api.com (free, non-commercial terms apply)");
    }

    /** 解析 ipinfo JSON（包级可见便于单测；不联网）。 */
    IpGeoResult parseIpInfo(JsonNode root, String fallbackIp) {
        if (root.path("bogon").asBoolean(false)) {
            throw new BizException(ErrorCode.IP_INVALID);
        }
        String loc = root.path("loc").asText("");
        String[] parts = loc.split(",");
        Double lat = null;
        Double lon = null;
        if (parts.length == 2) {
            try {
                lat = Double.parseDouble(parts[0].trim());
                lon = Double.parseDouble(parts[1].trim());
            } catch (NumberFormatException ignored) {
                // fallthrough -> requireCoords
            }
        }
        requireCoords(lat, lon);
        String ip = textOrNull(root, "ip");
        return new IpGeoResult(
                ip != null ? ip : fallbackIp,
                lat, lon,
                upperOrNull(textOrNull(root, "country")),
                textOrNull(root, "country_name"),
                textOrNull(root, "region"),
                textOrNull(root, "city"),
                textOrNull(root, "postal"),
                textOrNull(root, "timezone"),
                firstText(root, "org", "asn"),
                "ipinfo",
                "IP geolocation by ipinfo.io (free tier; see ipinfo.io terms)");
    }

    private static void requireCoords(Double lat, Double lon) {
        if (lat == null || lon == null || lat.isNaN() || lon.isNaN()
                || lat < -90 || lat > 90 || lon < -180 || lon > 180) {
            throw new BizException(ErrorCode.IP_LOCATE_FAILED);
        }
    }

    private static String firstText(JsonNode root, String... fields) {
        for (String f : fields) {
            String v = textOrNull(root, f);
            if (v != null) {
                return v;
            }
        }
        return null;
    }

    private static String textOrNull(JsonNode root, String field) {
        JsonNode n = root.path(field);
        if (n.isMissingNode() || n.isNull()) {
            return null;
        }
        String v = n.asText("").trim();
        return v.isEmpty() ? null : v;
    }

    private static Double doubleOrNull(JsonNode root, String field) {
        JsonNode n = root.path(field);
        if (n.isMissingNode() || n.isNull()) {
            return null;
        }
        try {
            return n.isNumber() ? n.asDouble() : Double.parseDouble(n.asText().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String upperOrNull(String s) {
        return s == null ? null : s.toUpperCase(Locale.ROOT);
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    /**
     * 校验并归一化 IP 字面量（只接受公网 IPv4/IPv6；拒绝域名/私网/回环/保留段）。
     *
     * @param raw 输入
     * @return 归一化 IP（IPv4 原样；IPv6 小写压缩形式）
     * @throws BizException {@link ErrorCode#IP_INVALID}
     */
    public static String normalizeAndValidateIp(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new BizException(ErrorCode.IP_INVALID);
        }
        String ip = raw.trim();
        if (ip.startsWith("[") && ip.endsWith("]")) {
            ip = ip.substring(1, ip.length() - 1).trim();
        }
        boolean v4 = IPV4.matcher(ip).matches();
        boolean v6 = !v4 && ip.contains(":") && ip.indexOf('%') < 0 && IPV6_CHARS.matcher(ip).matches();
        if (!v4 && !v6) {
            throw new BizException(ErrorCode.IP_INVALID);
        }
        InetAddress addr;
        try {
            addr = InetAddress.getByName(ip); // 字面量已校验，不触发 DNS
        } catch (Exception e) {
            throw new BizException(ErrorCode.IP_INVALID);
        }
        if (v4 && !(addr instanceof Inet4Address) || v6 && !(addr instanceof Inet6Address)) {
            throw new BizException(ErrorCode.IP_INVALID);
        }
        if (addr.isAnyLocalAddress() || addr.isLoopbackAddress() || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress() || addr.isMulticastAddress()) {
            throw new BizException(ErrorCode.IP_INVALID);
        }
        if (v4) {
            String[] seg = ip.split("\\.");
            int a = Integer.parseInt(seg[0]);
            int b = Integer.parseInt(seg[1]);
            int c = Integer.parseInt(seg[2]);
            int d = Integer.parseInt(seg[3]);
            if (a == 0 || a == 10 || a == 127 || a >= 224
                    || (a == 100 && b >= 64 && b <= 127)
                    || (a == 169 && b == 254)
                    || (a == 172 && b >= 16 && b <= 31)
                    || (a == 192 && b == 168)
                    || (a == 192 && b == 0 && (c == 0 || c == 2))
                    || (a == 192 && b == 0 && c == 0)
                    || (a == 198 && (b == 18 || b == 19))
                    || (a == 198 && b == 51 && c == 100)
                    || (a == 203 && b == 0 && c == 113)
                    || (a == 192 && b == 88 && c == 99)) {
                throw new BizException(ErrorCode.IP_INVALID);
            }
            if (seg[0].length() > 1 && seg[0].startsWith("0")) {
                throw new BizException(ErrorCode.IP_INVALID);
            }
            return a + "." + b + "." + c + "." + d;
        }
        // IPv6：拒绝 IPv4-mapped 私网/回环（InetAddress 已判部分）与 ULA/链路本地
        String low = ip.toLowerCase(Locale.ROOT);
        if (low.equals("::") || low.equals("::1") || low.startsWith("fc") || low.startsWith("fd")
                || low.startsWith("fe8") || low.startsWith("fe9") || low.startsWith("fea") || low.startsWith("feb")
                || low.startsWith("ff") || low.startsWith("::ffff:")) {
            throw new BizException(ErrorCode.IP_INVALID);
        }
        return addr.getHostAddress().toLowerCase(Locale.ROOT);
    }

    /**
     * IP 定位结果（供应商原始 + 归一化字段）。
     */
    public record IpGeoResult(
            String ip,
            double lat,
            double lon,
            String countryCode,
            String country,
            String region,
            String city,
            String postalCode,
            String timezone,
            String isp,
            String source,
            String licence
    ) {
    }
}
