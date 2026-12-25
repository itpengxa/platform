package com.caopan.platform.geo.report;

import com.caopan.platform.geo.entity.GeoRegion;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StreetUpwardMatcherTest {

    @Test
    void candidatesForStage_streetPrefersRoad() {
        Map<String, String> addr = new LinkedHashMap<>();
        addr.put("road", "Đường Nguyễn Như Trang");
        addr.put("county", "Phường Thống Nhất");
        addr.put("state", "Tỉnh Phú Thọ");
        addr.put("country_code", "vn");

        var street = StreetUpwardMatcher.stagesStreetUpward().get(0);
        List<Map.Entry<String, String>> l5 = StreetUpwardMatcher.candidatesForStage(addr, street);
        assertEquals(1, l5.size());
        assertEquals("road", l5.get(0).getKey());

        var district = StreetUpwardMatcher.stagesStreetUpward().get(1);
        List<Map.Entry<String, String>> l4 = StreetUpwardMatcher.candidatesForStage(addr, district);
        assertEquals("county", l4.get(0).getKey());
        assertEquals("Phường Thống Nhất", l4.get(0).getValue());
    }

    @Test
    void searchQueries_usesFullOsmName() {
        List<String> qs = StreetUpwardMatcher.searchQueries("Đường Nguyễn Như Trang");
        assertEquals(List.of("Đường Nguyễn Như Trang"), qs);

        List<String> ward = StreetUpwardMatcher.searchQueries("Phường Thống Nhất");
        assertEquals(List.of("Phường Thống Nhất"), ward);
    }

    @Test
    void pickBest_prefersExactThenCloser() {
        GeoRegion exactFar = region(1L, "ABC Street", 30, 120);
        GeoRegion prefixNear = region(2L, "ABC", 20.78, 105.35);
        StreetUpwardMatcher.ScoredHit hit = StreetUpwardMatcher.pickBest(
                List.of(exactFar, prefixNear), "ABC Street", 20.78, 105.35);
        assertNotNull(hit);
        assertEquals(1L, hit.region().getId());
        assertEquals("EXACT", hit.reason());
    }

    @Test
    void extractCountryCode_uppercases() {
        assertEquals("VN", StreetUpwardMatcher.extractCountryCode(Map.of("country_code", "vn")));
        assertNull(StreetUpwardMatcher.extractCountryCode(Map.of("country", "越南")));
    }

    @Test
    void normalize_fillsCommonFields() {
        Map<String, String> addr = new LinkedHashMap<>();
        addr.put("road", "Main St");
        addr.put("city", "Hanoi");
        addr.put("state", "Hanoi");
        addr.put("country", "Vietnam");
        addr.put("country_code", "vn");
        addr.put("postcode", "100000");
        var n = StreetUpwardMatcher.normalize(addr);
        assertEquals("Main St", n.getStreet());
        assertEquals("Hanoi", n.getCity());
        assertEquals("vn", n.getCountryCode());
        assertEquals("100000", n.getPostcode());
    }

    @Test
    void toAcceptLanguage_mapsZh() {
        assertEquals("zh-CN", ReverseGeocodeService.toAcceptLanguage("zh"));
        assertNull(ReverseGeocodeService.toAcceptLanguage(null));
        assertNull(ReverseGeocodeService.toAcceptLanguage(""));
        assertNull(ReverseGeocodeService.toAcceptLanguage("local"));
    }

    @Test
    void levelsStreetUpward_order() {
        assertEquals(List.of(5, 4, 3, 2, 1), StreetUpwardMatcher.levelsStreetUpward());
        assertTrue(StreetUpwardMatcher.candidatesForLevel(Map.of(), 5).isEmpty());
    }

    @Test
    void pickBest_prefersDeeperLevelOnEqualRank() {
        GeoRegion state = region(1L, 2, "Madrid", 40.4168, -3.7038);
        GeoRegion city = region(2L, 3, "Madrid", 40.4168, -3.7038);
        StreetUpwardMatcher.ScoredHit hit = StreetUpwardMatcher.pickBest(
                List.of(state, city), "Madrid", 40.4168, -3.7038);
        assertNotNull(hit);
        assertEquals(2L, hit.region().getId());
        assertEquals("EXACT", hit.reason());
    }

    @Test
    void pickBest_wordInNameIsContainsNotExact() {
        GeoRegion kota = region(10L, 3, "Kota Denpasar", -8.65, 115.22);
        StreetUpwardMatcher.ScoredHit hit = StreetUpwardMatcher.pickBest(
                List.of(kota), "Denpasar", -8.6705, 115.2126);
        assertNotNull(hit);
        assertEquals("CONTAINS", hit.reason());
        assertEquals(10L, hit.region().getId());
    }

    @Test
    void acceptAtStage_defersWeakPrefixButAcceptsExactAndContains() {
        GeoRegion mittelsachsen = region(20L, 3, "Mittelsachsen", 50.98, 13.03);
        StreetUpwardMatcher.ScoredHit weakPrefix = new StreetUpwardMatcher.ScoredHit(
                mittelsachsen, "PREFIX", 100, 180.0);
        assertTrue(!StreetUpwardMatcher.acceptAtStage(1, weakPrefix), "DISTRICT 远距离前缀不应立即采信");

        StreetUpwardMatcher.ScoredHit missingCoordsPrefix = new StreetUpwardMatcher.ScoredHit(
                mittelsachsen, "PREFIX", 100, Double.MAX_VALUE);
        assertTrue(!StreetUpwardMatcher.acceptAtStage(1, missingCoordsPrefix), "无坐标前缀不应立即采信");

        GeoRegion berlin = region(21L, 2, "Berlin", 52.52, 13.405);
        StreetUpwardMatcher.ScoredHit exactCity = new StreetUpwardMatcher.ScoredHit(
                berlin, "EXACT", 300, Double.MAX_VALUE);
        assertTrue(StreetUpwardMatcher.acceptAtStage(2, exactCity));
        assertTrue(StreetUpwardMatcher.acceptAtStage(1, exactCity));

        GeoRegion kota = region(22L, 3, "Kota Denpasar", -8.65, 115.22);
        StreetUpwardMatcher.ScoredHit contains = new StreetUpwardMatcher.ScoredHit(
                kota, "CONTAINS", 200, Double.MAX_VALUE);
        assertTrue(StreetUpwardMatcher.acceptAtStage(1, contains), "完整词包含可用于 Jakarta Selatan/Kota Denpasar");

        StreetUpwardMatcher.ScoredHit nearPrefix = new StreetUpwardMatcher.ScoredHit(
                region(23L, 4, "Meester Visserplein", 52.37, 4.9), "PREFIX", 100, 0.2);
        assertTrue(StreetUpwardMatcher.acceptAtStage(0, nearPrefix), "邻近街道前缀可采信");

        StreetUpwardMatcher.ScoredHit cityPrefix = new StreetUpwardMatcher.ScoredHit(
                region(24L, 3, "Surabaya Kota", -7.25, 112.75), "PREFIX", 100, Double.MAX_VALUE);
        assertTrue(StreetUpwardMatcher.acceptAtStage(2, cityPrefix), "CITY 前缀作为兜底");
    }

    @Test
    void betterHit_rankThenLevelThenDistance() {
        GeoRegion deep = region(30L, 3, "X", 10, 10);
        GeoRegion shallow = region(31L, 2, "X", 10, 10);
        StreetUpwardMatcher.ScoredHit exactDeep = new StreetUpwardMatcher.ScoredHit(deep, "EXACT", 300, 5);
        StreetUpwardMatcher.ScoredHit prefixNear = new StreetUpwardMatcher.ScoredHit(shallow, "PREFIX", 100, 0);
        assertTrue(StreetUpwardMatcher.betterHit(exactDeep, prefixNear));
        assertTrue(!StreetUpwardMatcher.betterHit(prefixNear, exactDeep));
        StreetUpwardMatcher.ScoredHit exactShallow = new StreetUpwardMatcher.ScoredHit(shallow, "EXACT", 300, 0);
        assertTrue(StreetUpwardMatcher.betterHit(exactDeep, exactShallow), "同 EXACT 时更深层级优先");
    }

    @Test
    void betterHit_prefersPreferredStateOnEqualRank() {
        // Beauvais（Hauts-de-France）的 quarter "Argentine" 与 Savoie 的同名公社：同 EXACT L4 时优先同省/州候选
        GeoRegion wrong = region(40L, 4, "Argentine", 45.5, 6.1);
        wrong.setPath("/75/20006342/30165570/41650001/");
        GeoRegion right = region(41L, 4, "Beauvais", 49.43, 2.08);
        right.setPath("/75/20006345/30165555/41650002/");
        StreetUpwardMatcher.ScoredHit wrongHit = new StreetUpwardMatcher.ScoredHit(wrong, "EXACT", 300, Double.MAX_VALUE);
        StreetUpwardMatcher.ScoredHit rightHit = new StreetUpwardMatcher.ScoredHit(right, "EXACT", 300, Double.MAX_VALUE);
        Long hautsDeFrance = 20006345L;
        assertTrue(StreetUpwardMatcher.betterHit(rightHit, wrongHit, hautsDeFrance));
        assertTrue(!StreetUpwardMatcher.betterHit(wrongHit, rightHit, hautsDeFrance));
        // 无上下文时同分同层级同距离保持旧行为（先到者为优，不替换）
        assertTrue(!StreetUpwardMatcher.betterHit(rightHit, wrongHit));
        assertTrue(!StreetUpwardMatcher.matchesStateName(right, "Hauts-de-France"));
    }

    @Test
    void betterHit_closerWinsWhenDistanceDiffLarge() {
        GeoRegion london = region(50L, 3, "Westminster", 51.5122, -0.1530);
        GeoRegion cheshire = region(51L, 4, "Westminster", 53.2901, -2.9038);
        StreetUpwardMatcher.ScoredHit londonHit = new StreetUpwardMatcher.ScoredHit(london, "EXACT", 300, 0.5);
        StreetUpwardMatcher.ScoredHit cheshireHit = new StreetUpwardMatcher.ScoredHit(cheshire, "EXACT", 300, 250.0);
        assertTrue(StreetUpwardMatcher.betterHit(londonHit, cheshireHit));
        assertTrue(!StreetUpwardMatcher.betterHit(cheshireHit, londonHit));
    }

    private static GeoRegion region(Long id, String name, double lat, double lon) {
        return region(id, 5, name, lat, lon);
    }

    private static GeoRegion region(Long id, int level, String name, double lat, double lon) {
        GeoRegion r = new GeoRegion();
        r.setId(id);
        r.setName(name);
        r.setLevel(level);
        r.setLatitude(BigDecimal.valueOf(lat));
        r.setLongitude(BigDecimal.valueOf(lon));
        return r;
    }
}
