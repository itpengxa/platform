package com.caopan.platform.geo.service.impl;

import com.caopan.platform.api.service.GeoService;
import com.caopan.platform.api.vo.CountryVO;
import com.caopan.platform.api.vo.PostalCodeVO;
import com.caopan.platform.api.vo.RegionSearchVO;
import com.caopan.platform.api.vo.RegionTreeVO;
import com.caopan.platform.api.vo.RegionVO;
import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.common.util.LangUtil;
import com.caopan.platform.geo.entity.GeoCountry;
import com.caopan.platform.geo.entity.GeoPostalCode;
import com.caopan.platform.geo.entity.GeoRegion;
import com.caopan.platform.geo.service.support.GeoDataCache;
import com.caopan.platform.geo.service.support.GeoPostalCodeCache;
import com.caopan.platform.geo.service.support.PathUtil;
import com.caopan.platform.geo.service.support.PostalCodeNormalizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 行政区划服务实现（GEO-001 / platform-geo-service）。
 * <p>实现 {@link GeoService}：多语言 displayName、树组装、祖先链、国家维度前缀搜索。
 * 数据访问经 {@link GeoDataCache} 走三级缓存（L1 Caffeine → L2 Redis → L3 DB），只读无事务。</p>
 */
@Service
public class GeoServiceImpl implements GeoService {

    private static final Logger log = LoggerFactory.getLogger(GeoServiceImpl.class);

    private final GeoDataCache geoDataCache;
    private final GeoPostalCodeCache geoPostalCodeCache;

    public GeoServiceImpl(GeoDataCache geoDataCache, GeoPostalCodeCache geoPostalCodeCache) {
        this.geoDataCache = geoDataCache;
        this.geoPostalCodeCache = geoPostalCodeCache;
    }

    @Override
    public List<CountryVO> listCountries(String lang, String keyword) {
        log.debug("listCountries start, lang={}, keyword={}", lang, keyword);
        String kw = normalizeCountryKeyword(keyword);
        List<CountryVO> result = geoDataCache.listCountries(kw).stream()
                .map(c -> toCountryVO(c, lang))
                .toList();
        log.debug("listCountries end, size={}", result.size());
        return result;
    }

    @Override
    public List<RegionVO> listChildren(Long parentId, String lang) {
        log.debug("listChildren start, parentId={}, lang={}", parentId, lang);
        requirePositiveId(parentId);
        List<GeoRegion> children = geoDataCache.preferNextLevel(
                geoDataCache.findEnabledById(parentId),
                geoDataCache.listChildren(parentId));
        Map<Long, Integer> childCounts = countChildMap(children);
        List<RegionVO> result = children.stream()
                .map(r -> {
                    RegionVO vo = toRegionVO(r, lang);
                    vo.setIsLeaf(childCounts.getOrDefault(r.getId(), 0) == 0);
                    return vo;
                })
                .toList();
        log.debug("listChildren end, parentId={}, size={}", parentId, result.size());
        return result;
    }

    private Map<Long, Integer> countChildMap(List<GeoRegion> regions) {
        if (regions == null || regions.isEmpty()) {
            return Map.of();
        }
        return geoDataCache.countChildren(regions.stream().map(GeoRegion::getId).toList());
    }

    @Override
    public RegionTreeVO getTree(String countryCode, Long rootId, Integer depth, String lang) {
        log.debug("getTree start, countryCode={}, rootId={}, depth={}, lang={}", countryCode, rootId, depth, lang);
        GeoDataCache.TreeLoadResult loaded = geoDataCache.loadTreeNodes(countryCode, rootId, depth);
        RegionTreeVO tree = buildTree(loaded.nodes(), loaded.root().getId(), lang);
        if (tree == null) {
            tree = toRegionTreeVO(loaded.root(), lang);
        }
        log.debug("getTree end, countryCode={}, nodeCount={}", countryCode, loaded.nodes().size());
        return tree;
    }

    @Override
    public List<RegionVO> getPath(Long id, String lang) {
        log.debug("getPath start, id={}, lang={}", id, lang);
        requirePositiveId(id);
        Map<Long, GeoRegion> map = geoDataCache.listPathEntities(id).stream()
                .collect(Collectors.toMap(GeoRegion::getId, Function.identity(), (a, b) -> a, HashMap::new));
        GeoRegion current = map.get(id);
        if (current == null) {
            throw new BizException(ErrorCode.REGION_NOT_FOUND);
        }
        List<Long> ids = PathUtil.parsePathIds(current.getPath());
        if (ids.isEmpty()) {
            ids = List.of(current.getId());
        }
        List<RegionVO> path = ids.stream()
                .map(map::get)
                .filter(Objects::nonNull)
                .map(r -> toRegionVO(r, lang))
                .toList();
        // toList() 不可变；applyActualIsLeaf 需要可写列表
        path = new ArrayList<>(path);
        applyActualIsLeaf(path);
        log.debug("getPath end, id={}, depth={}", id, path.size());
        return path;
    }

    @Override
    public List<RegionSearchVO> search(String keyword, String countryCode, Integer level, Integer limit, String lang) {
        log.debug("search start, keyword={}, countryCode={}, level={}, limit={}, lang={}",
                keyword, countryCode, level, limit, lang);
        String kw = requireSearchKeyword(keyword);
        int lim = resolveLimit(limit);
        String code = requireIso2(countryCode);
        List<GeoRegion> hits = geoDataCache.search(kw, code, level, lim);
        if (hits.isEmpty()) {
            // 前缀无结果时尝试词边界宽松匹配（仅 L2/L3）：如 ID "Denpasar" → "Kota Denpasar"、
            // "Surabaya" → "Kota Surabaya"、"Jakarta Selatan" → "Kota Administrasi Jakarta Selatan"。
            hits = geoDataCache.searchLoose(kw, code, lim);
            if (level != null) {
                hits = hits.stream().filter(h -> level.equals(h.getLevel())).toList();
            }
        }
        if (hits.isEmpty()) {
            return List.of();
        }
        Map<Long, GeoRegion> ancestorCache = new HashMap<>();
        List<RegionSearchVO> result = new ArrayList<>(hits.size());
        for (GeoRegion hit : hits) {
            RegionSearchVO vo = toRegionSearchVO(hit, lang);
            vo.setFullPathName(buildFullPathName(hit, lang, ancestorCache));
            result.add(vo);
        }
        applyActualIsLeaf(result);
        log.debug("search end, size={}", result.size());
        return result;
    }

    private String buildFullPathName(GeoRegion hit, String lang, Map<Long, GeoRegion> ancestorCache) {
        List<Long> ids = PathUtil.parsePathIds(hit.getPath());
        List<Long> missing = ids.stream().filter(id -> !ancestorCache.containsKey(id)).toList();
        if (!missing.isEmpty()) {
            geoDataCache.listByIds(missing).forEach(r -> ancestorCache.put(r.getId(), r));
        }
        return ids.stream()
                .map(ancestorCache::get)
                .filter(Objects::nonNull)
                .map(r -> LangUtil.resolveDisplayName(lang, r.getName(), r.getNameEn(), r.getNameCh()))
                .collect(Collectors.joining("/"));
    }

    private RegionTreeVO buildTree(List<GeoRegion> nodes, Long rootId, String lang) {
        Map<Long, RegionTreeVO> map = nodes.stream()
                .collect(Collectors.toMap(
                        GeoRegion::getId,
                        n -> toRegionTreeVO(n, lang),
                        (a, b) -> a,
                        LinkedHashMap::new));
        RegionTreeVO root = null;
        for (GeoRegion node : nodes) {
            RegionTreeVO vo = map.get(node.getId());
            if (Objects.equals(node.getId(), rootId)) {
                root = vo;
                continue;
            }
            RegionTreeVO parent = map.get(node.getParentId());
            if (parent != null) {
                parent.getChildren().add(vo);
            }
        }
        map.values().forEach(vo -> {
            List<RegionTreeVO> children = vo.getChildren();
            vo.setIsLeaf(children == null || children.isEmpty());
        });
        return root;
    }

    private CountryVO toCountryVO(GeoCountry c, String lang) {
        CountryVO vo = new CountryVO();
        vo.setId(c.getId());
        vo.setIso2(c.getIso2());
        vo.setIso3(c.getIso3());
        vo.setName(c.getName());
        vo.setNameEn(c.getNameEn());
        vo.setNameCh(c.getNameCh());
        vo.setDisplayName(LangUtil.resolveDisplayName(lang, c.getName(), c.getNameEn(), c.getNameCh()));
        vo.setIconBase64(c.getIconBase64());
        vo.setPhoneCode(c.getPhoneCode());
        vo.setMaxLevel(c.getMaxLevel());
        return vo;
    }

    private RegionVO toRegionVO(GeoRegion r, String lang) {
        RegionVO vo = new RegionVO();
        fillRegion(vo, r, lang);
        return vo;
    }

    private RegionTreeVO toRegionTreeVO(GeoRegion r, String lang) {
        RegionTreeVO vo = new RegionTreeVO();
        fillRegion(vo, r, lang);
        return vo;
    }

    private RegionSearchVO toRegionSearchVO(GeoRegion r, String lang) {
        RegionSearchVO vo = new RegionSearchVO();
        fillRegion(vo, r, lang);
        return vo;
    }

    private void applyActualIsLeaf(List<? extends RegionVO> vos) {
        if (vos == null || vos.isEmpty()) {
            return;
        }
        List<GeoRegion> probe = vos.stream()
                .filter(vo -> vo != null && vo.getId() != null)
                .map(vo -> {
                    GeoRegion r = new GeoRegion();
                    r.setId(vo.getId());
                    return r;
                })
                .toList();
        Map<Long, Integer> counts = countChildMap(probe);
        vos.stream()
                .filter(vo -> vo != null && vo.getId() != null)
                .forEach(vo -> vo.setIsLeaf(counts.getOrDefault(vo.getId(), 0) == 0));
    }

    private void fillRegion(RegionVO vo, GeoRegion r, String lang) {
        vo.setId(r.getId());
        vo.setParentId(r.getParentId());
        vo.setCountryCode(r.getCountryCode());
        vo.setCode(r.getCode());
        vo.setName(r.getName());
        vo.setNameEn(r.getNameEn());
        vo.setNameCh(r.getNameCh());
        vo.setDisplayName(LangUtil.resolveDisplayName(lang, r.getName(), r.getNameEn(), r.getNameCh()));
        vo.setLevel(r.getLevel());
        vo.setRegionType(r.getRegionType());
        vo.setPath(r.getPath());
        vo.setIsLeaf(Objects.equals(r.getIsLeaf(), 1));
        vo.setLatitude(r.getLatitude());
        vo.setLongitude(r.getLongitude());
    }

    private static void requirePositiveId(Long id) {
        if (id == null || id <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
    }

    private static String requireIso2(String countryCode) {
        if (!StringUtils.hasText(countryCode) || countryCode.trim().length() != 2) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return countryCode.trim().toUpperCase();
    }

    private static String requireSearchKeyword(String keyword) {
        if (!StringUtils.hasText(keyword) || keyword.trim().length() > 64) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        String kw = keyword.trim();
        if (kw.length() < 2 || kw.indexOf('%') >= 0 || kw.indexOf('_') >= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return kw;
    }

    private static int resolveLimit(Integer limit) {
        int lim = limit == null ? 20 : limit;
        if (lim < 1 || lim > 100) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return lim;
    }

    private static String normalizeCountryKeyword(String keyword) {
        if (!StringUtils.hasText(keyword)) {
            return null;
        }
        String kw = keyword.trim();
        if (kw.isEmpty()) {
            return null;
        }
        if (kw.length() > 64 || kw.indexOf('%') >= 0 || kw.indexOf('_') >= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return kw.length() == 2 ? kw.toUpperCase() : kw;
    }

    @Override
    public List<PostalCodeVO> lookupPostalCodes(String countryCode, String city, Long regionId, Integer limit) {
        log.debug("lookupPostalCodes start, countryCode={}, city={}, regionId={}, limit={}",
                countryCode, city, regionId, limit);
        String cc = requireIso2(countryCode);
        int lim = resolvePostalLimit(limit);
        String rawCity = normalizePostalCity(city);
        if (rawCity == null && (regionId == null || regionId <= 0)) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        if (regionId != null && regionId <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        ensureCountryEnabled(cc);
        List<GeoPostalCode> rows = rawCity != null
                ? lookupPostalByCity(cc, rawCity, lim)
                : lookupPostalByRegion(cc, regionId, lim);
        List<PostalCodeVO> result = rows.stream().map(this::toPostalCodeVO).toList();
        log.debug("lookupPostalCodes end, countryCode={}, size={}", cc, result.size());
        return result;
    }

    private void ensureCountryEnabled(String cc) {
        boolean exists = geoDataCache.listCountries(null).stream()
                .anyMatch(c -> c != null && cc.equalsIgnoreCase(c.getIso2()));
        if (!exists) {
            throw new BizException(ErrorCode.COUNTRY_NOT_FOUND);
        }
    }

    private List<GeoPostalCode> lookupPostalByCity(String cc, String rawCity, int limit) {
        List<String> variants = PostalCodeNormalizer.queryVariants(rawCity);
        if (variants.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        String alt = variants.size() > 1 ? variants.get(1) : null;
        return geoPostalCodeCache.searchByCity(cc, variants.get(0), alt, limit);
    }

    /**
     * 区划节点查邮编：L1 全国；L2 全省；L3 本节点；L4/L5 先直查绑定，L5 再继承父 L4 直绑（CN 区县→乡镇），
     * 再沿 L3 祖先继承（VN / JP 城市直绑 L3 → L4 继承），未命中再按节点名回退（L4）或 L3 子树聚合。
     */
    private List<GeoPostalCode> lookupPostalByRegion(String cc, Long regionId, int limit) {
        GeoRegion node = geoDataCache.findEnabledById(regionId);
        if (node == null || !cc.equalsIgnoreCase(node.getCountryCode())) {
            throw new BizException(ErrorCode.REGION_NOT_FOUND);
        }
        int level = node.getLevel() == null ? 0 : node.getLevel();
        if (level == 1) {
            return geoPostalCodeCache.listByCountry(cc, limit);
        }
        if (level == 2) {
            List<GeoPostalCode> hits = geoPostalCodeCache.listByProvinceRegion(cc, node.getId(), limit);
            if (!hits.isEmpty()) {
                return hits;
            }
            hits = fallbackPostalByProvince(cc, node, limit);
            if (!hits.isEmpty()) {
                return hits;
            }
            // 补全兜底：本省节点未直绑/名称未命中时，聚合后代区划已绑定的邮编（GEO-004）
            return geoPostalCodeCache.listBySubtree(cc, node.getId(), node.getPath(), limit);
        }
        if (level == 3) {
            List<GeoPostalCode> hits = geoPostalCodeCache.listByRegion(cc, node.getId(), limit);
            if (!hits.isEmpty()) {
                return hits;
            }
            hits = fallbackPostalByName(cc, node, limit);
            if (!hits.isEmpty()) {
                return hits;
            }
            // 补全兜底：L3 城市/县聚合其 L4 子节点的邮编（如 US county / MX municipality）
            return geoPostalCodeCache.listBySubtree(cc, node.getId(), node.getPath(), limit);
        }
        // L4/L5：先直查本节点绑定（非 VN L4 常见；CN L5 街道如直绑），再沿 L3 祖先继承（VN / JP 城市直绑 L3 → L4 继承）
        if (level >= 4) {
            List<GeoPostalCode> direct = geoPostalCodeCache.listByRegion(cc, node.getId(), limit);
            if (!direct.isEmpty()) {
                return direct;
            }
        }
        // L5 街道/乡镇：再继承父 L4 区县直绑（CN 区县邮编 → 乡镇；L5 父为 L4 时优先于 L3 市码）
        if (level == 5 && node.getParentId() != null) {
            GeoRegion parent = geoDataCache.findEnabledById(node.getParentId());
            if (parent != null && Integer.valueOf(4).equals(parent.getLevel())) {
                List<GeoPostalCode> parentHits = geoPostalCodeCache.listByRegion(cc, parent.getId(), limit);
                if (!parentHits.isEmpty()) {
                    return parentHits;
                }
            }
        }
        Long l3Id = findLevel3AncestorId(node);
        if (l3Id != null) {
            List<GeoPostalCode> hits = geoPostalCodeCache.listByRegion(cc, l3Id, limit);
            if (!hits.isEmpty()) {
                return hits;
            }
        }
        // L4（如 US 城市）按节点名回退；L5 为街道/末级，避免同名街道误命中城市邮编，不做名称回退
        if (level == 4) {
            List<GeoPostalCode> hits = fallbackPostalByName(cc, node, limit);
            if (!hits.isEmpty()) {
                return hits;
            }
        }
        // 补全兜底：L3 子树聚合（含 L4 子节点直绑的邮编；L4 无直绑/无 L3 直绑/名称未命中时继承 L3 辖区邮编）
        if (l3Id != null) {
            GeoRegion l3 = geoDataCache.findEnabledById(l3Id);
            if (l3 != null) {
                return geoPostalCodeCache.listBySubtree(cc, l3Id, l3.getPath(), limit);
            }
        }
        return List.of();
    }

    private List<GeoPostalCode> fallbackPostalByName(String cc, GeoRegion node, int limit) {
        for (String candidate : new String[]{node.getName(), node.getNameEn()}) {
            if (!StringUtils.hasText(candidate)) {
                continue;
            }
            List<String> variants = PostalCodeNormalizer.queryVariants(candidate);
            if (variants.isEmpty()) {
                continue;
            }
            String alt = variants.size() > 1 ? variants.get(1) : null;
            List<GeoPostalCode> hits = geoPostalCodeCache.searchByCity(cc, variants.get(0), alt, limit);
            if (!hits.isEmpty()) {
                return hits;
            }
        }
        return List.of();
    }

    /**
     * L2 节点回退：只按省级名查询，避免省名与同名城市混淆（如 California 城市 vs 加州）。
     */
    private List<GeoPostalCode> fallbackPostalByProvince(String cc, GeoRegion node, int limit) {
        List<String> candidates = new ArrayList<>();
        for (String candidate : new String[]{node.getName(), node.getNameEn()}) {
            if (!StringUtils.hasText(candidate)) {
                continue;
            }
            List<String> variants = PostalCodeNormalizer.queryVariants(candidate);
            if (!variants.isEmpty()) {
                candidates.add(variants.get(0));
            }
        }
        for (String norm : candidates) {
            List<GeoPostalCode> hits = geoPostalCodeCache.listByProvinceName(cc, norm, limit);
            if (!hits.isEmpty()) {
                return hits;
            }
        }
        // 前缀未命中时回退包含匹配（如 DE 区划 "Berlin" ↔ 邮编省名 "Land Berlin"）
        for (String norm : candidates) {
            List<GeoPostalCode> hits = geoPostalCodeCache.listByProvinceNameContains(cc, norm, limit);
            if (!hits.isEmpty()) {
                return hits;
            }
        }
        return List.of();
    }

    private Long findLevel3AncestorId(GeoRegion node) {
        GeoRegion cur = node;
        for (int i = 0; i < 4 && cur != null; i++) {
            if (cur.getLevel() != null && cur.getLevel() == 3) {
                return cur.getId();
            }
            Long pid = cur.getParentId();
            if (pid == null || pid <= 0) {
                return null;
            }
            cur = geoDataCache.findEnabledById(pid);
        }
        return null;
    }

    private PostalCodeVO toPostalCodeVO(GeoPostalCode p) {
        PostalCodeVO vo = new PostalCodeVO();
        vo.setCountryCode(p.getCountryCode());
        vo.setPostalCode(p.getPostalCode());
        vo.setCityName(p.getCityName());
        vo.setProvinceName(p.getProvinceName());
        vo.setAdmin2Name(p.getAdmin2Name());
        vo.setRegionId(p.getRegionId());
        vo.setProvinceRegionId(p.getProvinceRegionId());
        vo.setLatitude(p.getLatitude());
        vo.setLongitude(p.getLongitude());
        vo.setSource(p.getSource());
        return vo;
    }

    private static int resolvePostalLimit(Integer limit) {
        int lim = limit == null ? 20 : limit;
        if (lim < 1 || lim > 100) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return lim;
    }

    private static String normalizePostalCity(String city) {
        if (!StringUtils.hasText(city)) {
            return null;
        }
        String s = city.trim();
        if (s.length() < 2 || s.length() > 64 || s.indexOf('%') >= 0 || s.indexOf('_') >= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return s;
    }
}
