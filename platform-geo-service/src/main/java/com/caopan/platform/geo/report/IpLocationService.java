package com.caopan.platform.geo.report;

import com.caopan.platform.api.service.GeoGeocodeService;
import com.caopan.platform.api.service.GeoIpService;
import com.caopan.platform.api.vo.IpLocationVO;
import com.caopan.platform.api.vo.ReverseGeocodeVO;
import com.caopan.platform.geo.cache.GeoCacheKeys;
import com.caopan.platform.geo.cache.TieredCache;
import com.fasterxml.jackson.core.type.TypeReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * IP → 经纬度 → 详细地址（含邮编）服务（GEO-004 高保功能）。
 * <p>流程：{@link GeoIpClient} 定位 IP 得经纬度与国家/省/市/供应商邮编 → 调用
 * {@link GeoGeocodeService#reverse} 得本库/地图详细地址（含 postcode/postcodes）→ 合并：
 * 供应商邮编优先为主邮编（IP 级 ZIP 通常最贴近出口位置），本库反查邮编作为候选；
 * 无论本库是否命中，都会把邮编写入 {@code address.postcode} 与 {@code postalCode}/{@code postcodes}。</p>
 * <p>结果按 IP+lang 短缓存 30 分钟（{@code platform:geo:ip:*}），管理端 ALL/清缓存可清。</p>
 */
@Service
public class IpLocationService implements GeoIpService {

    private static final Logger log = LoggerFactory.getLogger(IpLocationService.class);
    private static final TypeReference<IpLocationVO> VO_TYPE = new TypeReference<>() {};
    private static final int MAX_POSTCODES = 20;

    private final GeoIpClient geoIpClient;
    private final GeoGeocodeService geoGeocodeService;
    private final TieredCache tieredCache;

    public IpLocationService(
            GeoIpClient geoIpClient,
            GeoGeocodeService geoGeocodeService,
            TieredCache tieredCache) {
        this.geoIpClient = geoIpClient;
        this.geoGeocodeService = geoGeocodeService;
        this.tieredCache = tieredCache;
    }

    @Override
    public IpLocationVO locateByIp(String ip, String lang) {
        String normalized = GeoIpClient.normalizeAndValidateIp(ip);
        String langKey = lang == null ? "" : lang.trim();
        String cacheKey = GeoCacheKeys.ip(normalized, langKey);
        IpLocationVO cached = tieredCache.get(
                cacheKey, VO_TYPE, GeoCacheKeys.L2_IP_TTL, () -> load(normalized, langKey));
        if (cached == null) {
            throw new com.caopan.platform.common.exception.BizException(
                    com.caopan.platform.common.exception.ErrorCode.IP_LOCATE_FAILED);
        }
        return cached;
    }

    private IpLocationVO load(String ip, String lang) {
        GeoIpClient.IpGeoResult geo = geoIpClient.lookup(ip);
        String reverseLang = (lang == null || lang.isEmpty()) ? null : lang;
        ReverseGeocodeVO rev = null;
        try {
            rev = geoGeocodeService.reverse(geo.lat(), geo.lon(), reverseLang, geo.countryCode());
        } catch (RuntimeException e) {
            log.warn("ip reverse geocode failed, ip={}, lat={}, lon={}, err={}",
                    ip, geo.lat(), geo.lon(), e.toString());
        }

        IpLocationVO vo = new IpLocationVO();
        vo.setIp(StringUtils.hasText(geo.ip()) ? geo.ip() : ip);
        vo.setLatitude(geo.lat());
        vo.setLongitude(geo.lon());
        vo.setCountryCode(geo.countryCode());
        vo.setCountry(geo.country());
        vo.setRegion(geo.region());
        vo.setCity(geo.city());
        vo.setSource(geo.source());
        vo.setTimezone(geo.timezone());
        vo.setIsp(geo.isp());

        Map<String, String> address = new LinkedHashMap<>();
        String displayName = null;
        boolean reverseDetailed = false;
        if (rev != null) {
            if (rev.getAddress() != null) {
                address.putAll(rev.getAddress());
            }
            reverseDetailed = hasDetailedReverseAddress(rev);
            displayName = trimToNull(rev.getDisplayName());
            if (!reverseDetailed) {
                // 本库/供应商仅命中到州/国家级（如 IP 在城市但本库无该城市节点）：
                // 详细地址改用 IP 供应商的 市/州/国家 组合，避免 displayName 只有“国家/州”
                String providerDisplay = fallbackDisplayName(geo);
                if (StringUtils.hasText(geo.city()) || StringUtils.hasText(geo.region())) {
                    displayName = providerDisplay;
                }
            }
            vo.setRegionId(rev.getId());
            vo.setAddresstype(rev.getAddresstype());
            vo.setReverseSource(StringUtils.hasText(rev.getClazz()) ? rev.getClazz() : "none");
            vo.setLicence(rev.getLicence());
        } else {
            vo.setReverseSource("ip-only");
            vo.setLicence(geo.licence());
        }

        putIfAbsent(address, "country", geo.country());
        putIfAbsent(address, "country_code", geo.countryCode() == null ? null : geo.countryCode().toLowerCase(Locale.ROOT));
        putIfAbsent(address, "state", geo.region());
        putIfAbsent(address, "city", geo.city());
        if (!StringUtils.hasText(vo.getCountry()) && StringUtils.hasText(address.get("country"))) {
            vo.setCountry(address.get("country"));
        }
        if (!StringUtils.hasText(vo.getCountryCode()) && StringUtils.hasText(address.get("country_code"))) {
            vo.setCountryCode(address.get("country_code").toUpperCase(Locale.ROOT));
        }
        if (!StringUtils.hasText(vo.getRegion()) && StringUtils.hasText(address.get("state"))) {
            vo.setRegion(address.get("state"));
        }
        if (!StringUtils.hasText(vo.getCity()) && StringUtils.hasText(address.get("city"))) {
            vo.setCity(address.get("city"));
        }

        String providerPostal = trimToNull(geo.postalCode());
        String reversePostal = rev == null ? null : trimToNull(rev.getPostcode());
        String addressPostal = trimToNull(address.get("postcode"));
        String primary = providerPostal != null ? providerPostal
                : (reversePostal != null ? reversePostal : addressPostal);

        List<String> postcodes = new ArrayList<>();
        addPostcode(postcodes, primary);
        if (reversePostal != null && !reversePostal.equals(primary)) {
            addPostcode(postcodes, reversePostal);
        }
        if (rev != null && reverseDetailed && rev.getPostcodes() != null) {
            for (String code : rev.getPostcodes()) {
                addPostcode(postcodes, code);
            }
        }
        if (primary != null) {
            address.put("postcode", primary);
            vo.setPostalCode(primary);
        }
        vo.setPostcodes(postcodes);
        vo.setAddress(address);
        vo.setDisplayName(displayName != null ? displayName : fallbackDisplayName(geo));
        return vo;
    }

    /**
     * 判断反查结果是否达到城市/街道级细节（避免把仅州/国家级的粗匹配当作“详细地址”）。
     * 邮编/国家/州字段不算细节；city/town/village/road/county/suburb/county 等任一存在即为详细。
     */
    private static boolean hasDetailedReverseAddress(ReverseGeocodeVO rev) {
        Map<String, String> addr = rev.getAddress();
        if (addr == null || addr.isEmpty()) {
            return false;
        }
        for (String key : new String[]{"city", "town", "village", "municipality", "county", "road",
                "house_number", "suburb", "neighbourhood", "neighborhood", "quarter", "district"}) {
            if (StringUtils.hasText(addr.get(key))) {
                return true;
            }
        }
        return false;
    }

    private static void putIfAbsent(Map<String, String> map, String key, String value) {
        if (StringUtils.hasText(value) && !StringUtils.hasText(map.get(key))) {
            map.put(key, value.trim());
        }
    }

    private static void addPostcode(List<String> list, String code) {
        String c = trimToNull(code);
        if (c != null && list.size() < MAX_POSTCODES && !list.contains(c)) {
            list.add(c);
        }
    }

    private static String fallbackDisplayName(GeoIpClient.IpGeoResult geo) {
        List<String> parts = new ArrayList<>();
        if (StringUtils.hasText(geo.city())) {
            parts.add(geo.city().trim());
        }
        if (StringUtils.hasText(geo.region())) {
            parts.add(geo.region().trim());
        }
        if (StringUtils.hasText(geo.country())) {
            parts.add(geo.country().trim());
        }
        return parts.isEmpty() ? geo.ip() : String.join(", ", parts);
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
