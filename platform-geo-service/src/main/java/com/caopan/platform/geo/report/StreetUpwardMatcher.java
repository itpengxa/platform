package com.caopan.platform.geo.report;

import com.caopan.platform.geo.entity.GeoRegion;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 街道级向上匹配：按 OSM 地址语义从细到粗，在本库候选层级中择优。
 * <p>各国 depth 不同（如 VN 街镇在 L4），故同一 OSM 字段会尝试多个 level。
 * OSM 分层/译名可能不准，匹配仅作参考。</p>
 */
public final class StreetUpwardMatcher {

    /** 匹配阶段：细地址 → 粗地址。 */
    public record MatchStage(String name, String[] osmKeys, int[] tryLevels) {
    }

    private static final List<MatchStage> STAGES = List.of(
            new MatchStage("STREET",
                    new String[]{"road", "pedestrian", "footway", "path", "cycleway", "residential", "street"},
                    new int[]{5, 4}),
            new MatchStage("DISTRICT",
                    new String[]{"suburb", "neighbourhood", "neighborhood", "city_district", "district",
                            "borough", "quarter", "county", "city_block"},
                    new int[]{4, 3}),
            new MatchStage("CITY",
                    new String[]{"city", "town", "municipality", "village", "hamlet"},
                    new int[]{4, 3, 2}),
            new MatchStage("STATE",
                    new String[]{"state", "province", "region", "state_district"},
                    new int[]{2})
    );

    /** 前缀匹配在街道/区县阶段仅接受邻近候选（公里）；无坐标或远距离前缀留待后续阶段精确命中。 */
    private static final double PREFIX_ACCEPT_KM = 25.0;
    private static final int RANK_CONTAINS = 200;
    /** 同强度候选距离差超过该阈值时以距离优先（如 Westminster L3 伦敦 vs Cheshire L4 同名 ward 相距 250km）。 */
    private static final double DISTANCE_TIE_KM = 25.0;

    private StreetUpwardMatcher() {
    }

    public static List<MatchStage> stagesStreetUpward() {
        return STAGES;
    }

    /**
     * 从 address 中按优先级取出该阶段候选（key→value），去重保序。
     */
    public static List<Map.Entry<String, String>> candidatesForStage(Map<String, String> address, MatchStage stage) {
        List<Map.Entry<String, String>> out = new ArrayList<>();
        if (address == null || address.isEmpty() || stage == null) {
            return out;
        }
        for (String key : stage.osmKeys()) {
            String val = address.get(key);
            if (!StringUtils.hasText(val)) {
                continue;
            }
            String trimmed = val.trim();
            boolean dup = out.stream().anyMatch(e -> e.getValue().equalsIgnoreCase(trimmed));
            if (!dup) {
                out.add(Map.entry(key, trimmed));
            }
        }
        return out;
    }

    /** @deprecated 兼容旧测试；请用 {@link #candidatesForStage} */
    @Deprecated
    public static List<Map.Entry<String, String>> candidatesForLevel(Map<String, String> address, int level) {
        for (MatchStage stage : STAGES) {
            for (int lv : stage.tryLevels()) {
                if (lv == level) {
                    return candidatesForStage(address, stage);
                }
            }
        }
        return List.of();
    }

    /** @deprecated 兼容旧测试 */
    @Deprecated
    public static List<Integer> levelsStreetUpward() {
        return List.of(5, 4, 3, 2, 1);
    }

    /**
     * 生成搜索用 query：直接用 OSM 原名（本库 name/nameEn/nameCh 可命中则不必剥前缀）。
     */
    public static List<String> searchQueries(String osmValue) {
        List<String> queries = new ArrayList<>();
        if (!StringUtils.hasText(osmValue)) {
            return queries;
        }
        String raw = osmValue.trim();
        addQuery(queries, raw);
        if (raw.length() > 64) {
            addQuery(queries, raw.substring(0, 64).trim());
        }
        return queries;
    }

    private static void addQuery(List<String> queries, String q) {
        if (!StringUtils.hasText(q)) {
            return;
        }
        String t = q.trim();
        if (t.length() < 2 || t.indexOf('%') >= 0 || t.indexOf('_') >= 0) {
            return;
        }
        if (t.length() > 64) {
            t = t.substring(0, 64).trim();
        }
        String finalT = t;
        boolean dup = queries.stream().anyMatch(x -> x.equalsIgnoreCase(finalT));
        if (!dup) {
            queries.add(t);
        }
    }

    /**
     * 候选比较（无州/省上下文）：命中强度（精确 300 &gt; 词内包含 200 &gt; 词首前缀 100）优先，
     * 同强度优先更深层级，再比距离。
     * <p>层级优先用于消歧同名的 L2/L3/L4（如 Madrid 既是大区/省也是市镇，取更细节点）。</p>
     */
    static boolean betterHit(ScoredHit candidate, ScoredHit current) {
        return betterHit(candidate, current, null);
    }

    /**
     * 候选比较（带原始地址 state/province 对应的 L2 上下文）：
     * 强度 &gt; 是否位于同一 L2（避免街坊名/同名小镇跨省误命中，如 Beauvais 的 quarter Argentine
     * 误中 Savoie 的 Argentine 公社）&gt; 距离（差 &gt;25km 以近者优先）&gt; 层级（更深）&gt; 距离。
     */
    static boolean betterHit(ScoredHit candidate, ScoredHit current, Long preferredStateId) {
        if (candidate == null) {
            return false;
        }
        if (current == null) {
            return true;
        }
        if (candidate.rank() != current.rank()) {
            return candidate.rank() > current.rank();
        }
        if (preferredStateId != null) {
            boolean cMatch = inState(candidate.region(), preferredStateId);
            boolean bMatch = inState(current.region(), preferredStateId);
            if (cMatch != bMatch) {
                return cMatch;
            }
        }
        boolean candKnown = candidate.distanceKm() < Double.MAX_VALUE;
        boolean curKnown = current.distanceKm() < Double.MAX_VALUE;
        if (candKnown && curKnown
                && Math.abs(candidate.distanceKm() - current.distanceKm()) > DISTANCE_TIE_KM) {
            return candidate.distanceKm() < current.distanceKm();
        }
        int cl = candidate.region().getLevel() == null ? 0 : candidate.region().getLevel();
        int bl = current.region().getLevel() == null ? 0 : current.region().getLevel();
        if (cl != bl) {
            return cl > bl;
        }
        return candidate.distanceKm() < current.distanceKm();
    }

    /**
     * 阶段命中是否可直接采信（避免弱前缀跨阶段误命中）：
     * <ul>
     *   <li>EXACT/CONTAINS：直接采信（如 Madrid ↔ Madrid、Denpasar ↔ Kota Denpasar）；</li>
     *   <li>STREET/DISTRICT 的 PREFIX：仅当候选有坐标且 ≤25km（如 NL 街道），否则延后，
     *       继续尝试 CITY/STATE 的精确命中（避免 Mitte → Mittelsachsen、Sol → Solana de los Barros）；</li>
     *   <li>CITY/STATE 的 PREFIX：作为兜底采信。</li>
     * </ul>
     *
     * @param stageIndex 阶段序号（0=STREET,1=DISTRICT,2=CITY,3=STATE）
     * @param hit        候选命中
     * @return 是否立即采信
     */
    static boolean acceptAtStage(int stageIndex, ScoredHit hit) {
        if (hit == null) {
            return false;
        }
        if (hit.rank() >= RANK_CONTAINS) {
            return true;
        }
        if (stageIndex <= 1) {
            return hit.distanceKm() <= PREFIX_ACCEPT_KM;
        }
        return true;
    }

    /**
     * 在候选区划中择优：精确 &gt; 包含 &gt; 前缀命中，同分再比层级与坐标距离。
     */
    public static ScoredHit pickBest(List<GeoRegion> hits, String query, double lat, double lon) {
        return pickBest(hits, query, lat, lon, null);
    }

    /**
     * 在候选区划中择优（带原始地址 state 对应的 L2 上下文，优先同省/州候选）。
     */
    public static ScoredHit pickBest(List<GeoRegion> hits, String query, double lat, double lon,
                                     Long preferredStateId) {
        if (hits == null || hits.isEmpty() || !StringUtils.hasText(query)) {
            return null;
        }
        ScoredHit best = null;
        String q = query.trim().toLowerCase(Locale.ROOT);
        for (GeoRegion r : hits) {
            Score score = scoreRegion(r, q, lat, lon);
            if (score == null) {
                continue;
            }
            ScoredHit candidate = new ScoredHit(r, score.reason, score.rank, score.distanceKm);
            if (betterHit(candidate, best, preferredStateId)) {
                best = candidate;
            }
        }
        return best;
    }

    /** 候选区划是否位于指定的 L2（按 path 中是否包含 /stateId/ 判断）。 */
    static boolean inState(GeoRegion region, Long stateId) {
        if (region == null || stateId == null || !StringUtils.hasText(region.getPath())) {
            return false;
        }
        return region.getPath().contains("/" + stateId + "/");
    }

    /** 原始 OSM state/province/region 名是否与某个 L2 区划名（本地/英文/中文）精确匹配（忽略大小写）。 */
    public static boolean matchesStateName(GeoRegion region, String rawState) {
        if (region == null || !StringUtils.hasText(rawState)) {
            return false;
        }
        String target = rawState.trim();
        for (String name : namesOf(region)) {
            if (name.equalsIgnoreCase(target)) {
                return true;
            }
        }
        return false;
    }

    private static Score scoreRegion(GeoRegion r, String qLower, double lat, double lon) {
        String reason = null;
        int rank = 0;
        for (String name : namesOf(r)) {
            String n = name.toLowerCase(Locale.ROOT);
            if (n.equals(qLower)) {
                reason = "EXACT";
                rank = 300;
                break;
            }
            // 先判断词首前缀（如 Mittelfischbach ← Mitte = PREFIX 100），再判断词内包含
            // （如 Kota Denpasar ← Denpasar = CONTAINS 200）；避免词首前缀被误当作强包含。
            if (n.startsWith(qLower) || qLower.startsWith(n)) {
                if (rank < 100) {
                    reason = "PREFIX";
                    rank = 100;
                }
            } else if (n.contains(qLower) || qLower.contains(n)) {
                if (rank < 200) {
                    reason = "CONTAINS";
                    rank = 200;
                }
            }
        }
        if (rank == 0) {
            reason = "PREFIX";
            rank = 50;
        }
        double dist = distanceKm(r, lat, lon);
        return new Score(rank, dist, reason);
    }

    private static List<String> namesOf(GeoRegion r) {
        List<String> names = new ArrayList<>(3);
        if (StringUtils.hasText(r.getName())) {
            names.add(r.getName().trim());
        }
        if (StringUtils.hasText(r.getNameEn())) {
            names.add(r.getNameEn().trim());
        }
        if (StringUtils.hasText(r.getNameCh())) {
            names.add(r.getNameCh().trim());
        }
        return names;
    }

    public static double distanceKm(GeoRegion r, double lat, double lon) {
        if (r == null || r.getLatitude() == null || r.getLongitude() == null) {
            return Double.MAX_VALUE;
        }
        return haversineKm(lat, lon, r.getLatitude().doubleValue(), r.getLongitude().doubleValue());
    }

    public static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.sqrt(a));
    }

    public static String extractCountryCode(Map<String, String> address) {
        if (address == null) {
            return null;
        }
        String code = address.get("country_code");
        if (!StringUtils.hasText(code)) {
            code = address.get("countryCode");
        }
        if (!StringUtils.hasText(code) || code.trim().length() != 2) {
            return null;
        }
        return code.trim().toUpperCase(Locale.ROOT);
    }

    public static NormalizedAddress normalize(Map<String, String> address) {
        NormalizedAddress n = new NormalizedAddress();
        if (address == null) {
            return n;
        }
        n.setCountry(first(address, "country"));
        String cc = extractCountryCode(address);
        n.setCountryCode(cc == null ? null : cc.toLowerCase(Locale.ROOT));
        n.setState(first(address, "state", "province", "region"));
        n.setCity(first(address, "city", "town", "municipality", "village"));
        n.setDistrict(first(address, "city_district", "district", "borough"));
        n.setSuburb(first(address, "suburb", "neighbourhood", "neighborhood"));
        n.setCounty(first(address, "county"));
        n.setStreet(first(address, "road", "pedestrian", "street"));
        n.setHouseNumber(first(address, "house_number"));
        n.setPostcode(first(address, "postcode", "postal_code"));
        return n;
    }

    /** 归一化地址（内部使用，不对外暴露）。 */
    public static class NormalizedAddress {
        private String country;
        private String countryCode;
        private String state;
        private String city;
        private String district;
        private String suburb;
        private String county;
        private String street;
        private String houseNumber;
        private String postcode;

        public String getCountry() { return country; }
        public void setCountry(String country) { this.country = country; }
        public String getCountryCode() { return countryCode; }
        public void setCountryCode(String countryCode) { this.countryCode = countryCode; }
        public String getState() { return state; }
        public void setState(String state) { this.state = state; }
        public String getCity() { return city; }
        public void setCity(String city) { this.city = city; }
        public String getDistrict() { return district; }
        public void setDistrict(String district) { this.district = district; }
        public String getSuburb() { return suburb; }
        public void setSuburb(String suburb) { this.suburb = suburb; }
        public String getCounty() { return county; }
        public void setCounty(String county) { this.county = county; }
        public String getStreet() { return street; }
        public void setStreet(String street) { this.street = street; }
        public String getHouseNumber() { return houseNumber; }
        public void setHouseNumber(String houseNumber) { this.houseNumber = houseNumber; }
        public String getPostcode() { return postcode; }
        public void setPostcode(String postcode) { this.postcode = postcode; }
    }

    private static String first(Map<String, String> address, String... keys) {
        for (String k : keys) {
            String v = address.get(k);
            if (StringUtils.hasText(v)) {
                return v.trim();
            }
        }
        return null;
    }

    public record ScoredHit(GeoRegion region, String reason, int rank, double distanceKm) {
        public ScoredHit {
            Objects.requireNonNull(region);
        }
    }

    private record Score(int rank, double distanceKm, String reason) {
    }
}
