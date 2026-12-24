package com.caopan.platform.geo.cache;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeoCacheKeysTest {

    @Test
    void isGeoDataKey_acceptsDataNamespaces() {
        assertTrue(GeoCacheKeys.isGeoDataKey("platform:geo:countries:"));
        assertTrue(GeoCacheKeys.isGeoDataKey("platform:geo:countries:vn"));
        assertTrue(GeoCacheKeys.isGeoDataKey("platform:geo:children:1"));
        assertTrue(GeoCacheKeys.isGeoDataKey("platform:geo:path:2"));
        assertTrue(GeoCacheKeys.isGeoDataKey("platform:geo:region:3"));
        assertTrue(GeoCacheKeys.isGeoDataKey("platform:geo:tree:VN:0:3"));
        assertTrue(GeoCacheKeys.isGeoDataKey("platform:geo:postal:city:VN:hanoi:-:20"));
        assertTrue(GeoCacheKeys.isGeoDataKey("platform:geo:postal:region:VN:30000000:20"));
        assertTrue(GeoCacheKeys.isGeoDataKey("platform:geo:search:VN:-:20:Ha"));
        assertTrue(GeoCacheKeys.isGeoDataKey("platform:geo:ip:8.8.8.8:zh"));
        assertTrue(GeoCacheKeys.isGeoDataKey("platform:geo:postal:subtree:BR:30155764:20"));
    }

    @Test
    void isGeoDataKey_rejectsRateLimitAndAuth() {
        assertFalse(GeoCacheKeys.isGeoDataKey("platform:geo:rl:127.0.0.1:default"));
        assertFalse(GeoCacheKeys.isGeoDataKey("platform:auth:valid:abc"));
        assertFalse(GeoCacheKeys.isGeoDataKey("other:key"));
        assertFalse(GeoCacheKeys.isGeoDataKey(null));
    }

    @Test
    void postalKeys_shapeAndCountryPattern() {
        assertEquals("platform:geo:postal:city:VN:hanoi:-:20",
                GeoCacheKeys.postalCity("VN", "hanoi", null, 20));
        assertEquals("platform:geo:postal:city:VN:hochiminhcity:hochiminh:5",
                GeoCacheKeys.postalCity("VN", "hochiminhcity", "hochiminh", 5));
        assertEquals("platform:geo:postal:region:VN:30000000:20",
                GeoCacheKeys.postalRegion("VN", 30000000L, 20));
        assertEquals("platform:geo:postal:province:VN:20000000:20",
                GeoCacheKeys.postalProvince("VN", 20000000L, 20));
        assertEquals("platform:geo:postal:country:VN:20",
                GeoCacheKeys.postalCountry("VN", 20));
        assertEquals("platform:geo:postal:province-name:US:california:20",
                GeoCacheKeys.postalProvinceName("US", "california", 20));
        assertTrue(GeoCacheKeys.isGeoDataKey("platform:geo:postal:province-name:US:california:20"));
        assertEquals("platform:geo:postal:*:VN:*",
                GeoCacheKeys.postalCountryPattern("vn"));
        assertTrue(GeoCacheKeys.DATA_CLEAR_PATTERNS.contains(GeoCacheKeys.PATTERN_POSTAL));
        assertEquals("platform:geo:postal:subtree:BR:30155764:20",
                GeoCacheKeys.postalSubtree("BR", 30155764L, 20));
    }

    @Test
    void ipKeys_shapePatternAndKeyType() {
        assertEquals("platform:geo:ip:8.8.8.8:zh", GeoCacheKeys.ip("8.8.8.8", "zh"));
        assertEquals("platform:geo:ip:2001:4860:4860::8888:local", GeoCacheKeys.ip("2001:4860:4860::8888", null));
        assertTrue(GeoCacheKeys.DATA_CLEAR_PATTERNS.contains(GeoCacheKeys.PATTERN_IP));
        assertEquals("platform:geo:ip:8.8.8.8:zh",
                GeoCacheKeyType.IP.buildKey(Map.of("ip", "8.8.8.8", "lang", "zh")));
        assertTrue(GeoCacheKeyType.catalog().stream().anyMatch(m -> "ip".equals(m.get("code"))));
        assertEquals(GeoCacheKeys.L2_IP_TTL, java.time.Duration.ofMinutes(30));
    }

    @Test
    void searchKeys_shapePatternAndKeyType() {
        assertEquals("platform:geo:search:VN:3:20:Ha",
                GeoCacheKeys.search("VN", 3, " Ha ", 20));
        assertEquals("platform:geo:search:VN:-:20:Ha",
                GeoCacheKeys.search("VN", null, "Ha", 20));
        assertEquals("platform:geo:search:VN:*", GeoCacheKeys.searchCountryPattern("vn"));
        assertTrue(GeoCacheKeys.DATA_CLEAR_PATTERNS.contains(GeoCacheKeys.PATTERN_SEARCH));
        assertEquals("platform:geo:search:VN:3:20:Ha",
                GeoCacheKeyType.SEARCH.buildKey(Map.of(
                        "countryCode", "vn", "keyword", "Ha", "level", "3", "limit", "20")));
        assertEquals("platform:geo:search:VN:-:20:Ha",
                GeoCacheKeyType.SEARCH.buildKey(Map.of("countryCode", "VN", "keyword", "Ha")));
    }

    @Test
    void cacheKeyType_postalBuildsSameCityKey() {
        assertEquals("platform:geo:postal:city:VN:hanoi:-:20",
                GeoCacheKeyType.POSTAL.buildKey(Map.of("countryCode", "vn", "city", "Hà Nội")));
        assertEquals("platform:geo:postal:city:VN:hochiminhcity:hochiminh:5",
                GeoCacheKeyType.POSTAL.buildKey(Map.of(
                        "countryCode", "VN", "city", "Ho Chi Minh City", "limit", "5")));
        assertTrue(GeoCacheKeyType.catalog().stream().anyMatch(m -> "postal".equals(m.get("code"))));
        assertTrue(GeoCacheKeyType.catalog().stream().anyMatch(m -> "search".equals(m.get("code"))));
    }
}
