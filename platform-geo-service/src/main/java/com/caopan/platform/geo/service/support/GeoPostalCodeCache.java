package com.caopan.platform.geo.service.support;

import com.caopan.platform.geo.cache.GeoCacheKeys;
import com.caopan.platform.geo.cache.TieredCache;
import com.caopan.platform.geo.entity.GeoPostalCode;
import com.caopan.platform.geo.mapper.GeoPostalCodeMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;

/**
 * 邮政编码查询缓存门面（GEO-003）。
 * <p>查询走 L1 Caffeine → L2 Redis → L3 DB；空结果返回 null 以触发短 TTL 负缓存，避免错字/冷门城市长期占缓存。
 * 离线导入或邮编数据变更后需清理缓存（管理端 scope=ALL，或按国家清 {@code platform:geo:postal:*:CC:*}）。</p>
 */
@Component
public class GeoPostalCodeCache {

    private static final Logger log = LoggerFactory.getLogger(GeoPostalCodeCache.class);

    private static final TypeReference<List<GeoPostalCode>> POSTAL_LIST =
            new TypeReference<List<GeoPostalCode>>() {};

    private final GeoPostalCodeMapper geoPostalCodeMapper;
    private final TieredCache tieredCache;

    /**
     * 注入依赖构造。
     *
     * @param geoPostalCodeMapper 邮编 Mapper
     * @param tieredCache         三级缓存
     */
    public GeoPostalCodeCache(GeoPostalCodeMapper geoPostalCodeMapper, TieredCache tieredCache) {
        this.geoPostalCodeMapper = geoPostalCodeMapper;
        this.tieredCache = tieredCache;
    }

    /**
     * 按国家 + 归一化城市名/备选键查询邮编（走缓存）。
     */
    public List<GeoPostalCode> searchByCity(String countryCode, String cityNorm, String cityAlt, int limit) {
        String cc = countryCode == null ? "" : countryCode.trim().toUpperCase();
        String key = GeoCacheKeys.postalCity(cc, cityNorm, cityAlt, limit);
        List<GeoPostalCode> rows = tieredCache.get(key, POSTAL_LIST, GeoCacheKeys.L2_POSTAL_TTL, () -> {
            log.info("L3 load postal by city, countryCode={}, cityNorm={}, alt={}, limit={}",
                    cc, cityNorm, cityAlt, limit);
            boolean admin2Ranking = "IN".equals(cc) || "ID".equals(cc);
            List<GeoPostalCode> list = geoPostalCodeMapper.searchByCity(
                    cc, cityNorm, cityAlt, admin2Ranking, limit);
            return list == null || list.isEmpty() ? null : list;
        });
        return rows == null ? Collections.emptyList() : rows;
    }

    /**
     * 按省级区划节点查询邮编（VN L2，走缓存）。
     */
    public List<GeoPostalCode> listByProvinceRegion(String countryCode, Long provinceRegionId, int limit) {
        String cc = countryCode == null ? "" : countryCode.trim().toUpperCase();
        String key = GeoCacheKeys.postalProvince(cc, provinceRegionId, limit);
        List<GeoPostalCode> rows = tieredCache.get(key, POSTAL_LIST, GeoCacheKeys.L2_POSTAL_TTL, () -> {
            log.info("L3 load postal by provinceRegion, countryCode={}, provinceRegionId={}, limit={}",
                    cc, provinceRegionId, limit);
            List<GeoPostalCode> list = geoPostalCodeMapper.listByProvinceRegion(provinceRegionId, limit);
            return list == null || list.isEmpty() ? null : list;
        });
        return rows == null ? Collections.emptyList() : rows;
    }

    /**
     * 按国家 + 归一化省级名查询该省下邮编（非 VN 的 L2 节点回退，走缓存）。
     */
    public List<GeoPostalCode> listByProvinceName(String countryCode, String provinceNorm, int limit) {
        String cc = countryCode == null ? "" : countryCode.trim().toUpperCase();
        String key = GeoCacheKeys.postalProvinceName(cc, provinceNorm, limit);
        List<GeoPostalCode> rows = tieredCache.get(key, POSTAL_LIST, GeoCacheKeys.L2_POSTAL_TTL, () -> {
            log.info("L3 load postal by province name, countryCode={}, provinceNorm={}, limit={}",
                    cc, provinceNorm, limit);
            List<GeoPostalCode> list = geoPostalCodeMapper.listByProvinceName(cc, provinceNorm, limit);
            return list == null || list.isEmpty() ? null : list;
        });
        return rows == null ? Collections.emptyList() : rows;
    }

    /**
     * 按省级名包含匹配（L2 最后回退，如 DE "Berlin" → "Land Berlin"；走缓存，独立 key 前缀 %）。
     */
    public List<GeoPostalCode> listByProvinceNameContains(String countryCode, String provinceNorm, int limit) {
        String cc = countryCode == null ? "" : countryCode.trim().toUpperCase();
        String key = GeoCacheKeys.postalProvinceName(cc, "%" + provinceNorm + "%", limit);
        List<GeoPostalCode> rows = tieredCache.get(key, POSTAL_LIST, GeoCacheKeys.L2_POSTAL_TTL, () -> {
            log.info("L3 load postal by province name contains, countryCode={}, provinceNorm={}, limit={}",
                    cc, provinceNorm, limit);
            List<GeoPostalCode> list = geoPostalCodeMapper.listByProvinceNameContains(cc, provinceNorm, limit);
            return list == null || list.isEmpty() ? null : list;
        });
        return rows == null ? Collections.emptyList() : rows;
    }

    /**
     * 按基层区划节点查询邮编（VN L3，走缓存）。
     */
    public List<GeoPostalCode> listByRegion(String countryCode, Long regionId, int limit) {
        String cc = countryCode == null ? "" : countryCode.trim().toUpperCase();
        String key = GeoCacheKeys.postalRegion(cc, regionId, limit);
        List<GeoPostalCode> rows = tieredCache.get(key, POSTAL_LIST, GeoCacheKeys.L2_POSTAL_TTL, () -> {
            log.info("L3 load postal by region, countryCode={}, regionId={}, limit={}", cc, regionId, limit);
            List<GeoPostalCode> list = geoPostalCodeMapper.listByRegion(regionId, limit);
            return list == null || list.isEmpty() ? null : list;
        });
        return rows == null ? Collections.emptyList() : rows;
    }

    /**
     * 按区划子树聚合查询邮编（L2/L3/L4 兜底继承，走缓存）。
     * <p>空结果返回空列表并触发负缓存；路径前缀为空时不查询。</p>
     */
    public List<GeoPostalCode> listBySubtree(String countryCode, Long regionId, String pathPrefix, int limit) {
        if (pathPrefix == null || pathPrefix.isBlank() || regionId == null) {
            return Collections.emptyList();
        }
        String cc = countryCode == null ? "" : countryCode.trim().toUpperCase();
        String key = GeoCacheKeys.postalSubtree(cc, regionId, limit);
        String prefix = pathPrefix.endsWith("/") ? pathPrefix : pathPrefix + "/";
        List<GeoPostalCode> rows = tieredCache.get(key, POSTAL_LIST, GeoCacheKeys.L2_POSTAL_TTL, () -> {
            log.info("L3 load postal by subtree, countryCode={}, regionId={}, prefix={}, limit={}",
                    cc, regionId, prefix, limit);
            List<GeoPostalCode> list = geoPostalCodeMapper.listByRegionSubtree(prefix, limit);
            return list == null || list.isEmpty() ? null : list;
        });
        return rows == null ? Collections.emptyList() : rows;
    }

    /**
     * 按国家查询邮编（L1 节点，走缓存）。
     */
    public List<GeoPostalCode> listByCountry(String countryCode, int limit) {
        String cc = countryCode == null ? "" : countryCode.trim().toUpperCase();
        String key = GeoCacheKeys.postalCountry(cc, limit);
        List<GeoPostalCode> rows = tieredCache.get(key, POSTAL_LIST, GeoCacheKeys.L2_POSTAL_TTL, () -> {
            log.info("L3 load postal by country, countryCode={}, limit={}", cc, limit);
            List<GeoPostalCode> list = geoPostalCodeMapper.listByCountry(cc, limit);
            return list == null || list.isEmpty() ? null : list;
        });
        return rows == null ? Collections.emptyList() : rows;
    }
}
