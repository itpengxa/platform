package com.caopan.platform.geo.service.support;

import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.geo.cache.GeoCacheKeys;
import com.caopan.platform.geo.cache.TieredCache;
import com.caopan.platform.geo.config.runtime.EffectiveCacheSettings;
import com.caopan.platform.geo.entity.GeoCountry;
import com.caopan.platform.geo.entity.GeoRegion;
import com.caopan.platform.geo.mapper.GeoCountryMapper;
import com.caopan.platform.geo.mapper.GeoRegionMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 地理数据缓存门面（GEO-001 / platform-geo-service）。
 * <p>封装 {@link TieredCache} 的 geo 特定键与加载逻辑：国家列表、子级、祖先链、子树、单节点。
 * 读路径 L1 Caffeine → L2 Redis → L3 Mapper/DB；负缓存防穿透，L3 singleflight 防击穿。
 * 供 {@link com.caopan.platform.geo.service.impl.GeoServiceImpl} 调用。</p>
 */
@Component
public class GeoDataCache {

    private static final Logger log = LoggerFactory.getLogger(GeoDataCache.class);

    private static final TypeReference<List<GeoCountry>> COUNTRY_LIST =
            new TypeReference<List<GeoCountry>>() {};
    private static final TypeReference<List<GeoRegion>> REGION_LIST =
            new TypeReference<List<GeoRegion>>() {};
    private static final TypeReference<GeoRegion> REGION =
            new TypeReference<GeoRegion>() {};
    private static final TypeReference<TreeLoadResult> TREE_RESULT =
            new TypeReference<TreeLoadResult>() {};

    private final GeoCountryMapper geoCountryMapper;
    private final GeoRegionMapper geoRegionMapper;
    private final TieredCache tieredCache;
    private final EffectiveCacheSettings cacheSettings;

    /**
     * 注入依赖构造。
     *
     * @param geoCountryMapper 国家 Mapper
     * @param geoRegionMapper  区划 Mapper
     * @param tieredCache      三级缓存
     * @param cacheSettings    缓存 TTL/容量（热生效）
     */
    public GeoDataCache(GeoCountryMapper geoCountryMapper,
                        GeoRegionMapper geoRegionMapper,
                        TieredCache tieredCache,
                        EffectiveCacheSettings cacheSettings) {
        this.geoCountryMapper = geoCountryMapper;
        this.geoRegionMapper = geoRegionMapper;
        this.tieredCache = tieredCache;
        this.cacheSettings = cacheSettings;
    }

    /**
     * 查询启用国家列表（走三级缓存；SQL 默认不查 icon_base64）。
     *
     * @param keyword 关键词，可空（iso2 精确或名称前缀）
     * @return 国家实体列表，不会为 null
     */
    public List<GeoCountry> listCountries(String keyword) {
        String key = GeoCacheKeys.countries(keyword);
        List<GeoCountry> list = tieredCache.get(key, COUNTRY_LIST, cacheSettings.countriesTtl(), () -> {
            log.info("L3 load countries, keyword={}", keyword);
            List<GeoCountry> rows = geoCountryMapper.listEnabled(keyword);
            return rows == null ? Collections.emptyList() : rows;
        });
        return list == null ? Collections.emptyList() : list;
    }

    /**
     * 按父节点查询直属子区划；父不存在抛 {@link ErrorCode#PARENT_NOT_FOUND}。
     * <p>加载时回填父节点 region 缓存，避免 Service 层重复打库。</p>
     *
     * @param parentId 父节点 ID
     * @return 子区划列表
     */
    public List<GeoRegion> listChildren(Long parentId) {
        String key = GeoCacheKeys.children(parentId);
        List<GeoRegion> list = tieredCache.get(key, REGION_LIST, cacheSettings.childrenTtl(), () -> {
            log.info("L3 load children, parentId={}", parentId);
            GeoRegion parent = geoRegionMapper.findEnabledById(parentId);
            if (parent == null) {
                tieredCache.putNegative(GeoCacheKeys.region(parentId));
                tieredCache.putNegative(key);
                throw new BizException(ErrorCode.PARENT_NOT_FOUND);
            }
            tieredCache.put(GeoCacheKeys.region(parentId), parent, cacheSettings.regionTtl());
            List<GeoRegion> children = geoRegionMapper.listByParentId(parentId);
            return children == null ? Collections.emptyList() : children;
        });
        // null = 负缓存（父不存在）
        if (list == null) {
            throw new BizException(ErrorCode.PARENT_NOT_FOUND);
        }
        return list;
    }

    /**
     * 加载祖先链实体列表（按当前节点 path 批量查 ID）。
     *
     * @param id 当前区划 ID
     * @return 祖先链实体（含自身）；不存在抛 {@link ErrorCode#REGION_NOT_FOUND}
     */
    public List<GeoRegion> listPathEntities(Long id) {
        String key = GeoCacheKeys.path(id);
        List<GeoRegion> list = tieredCache.get(key, REGION_LIST, cacheSettings.pathTtl(), () -> {
            log.info("L3 load path entities, id={}", id);
            GeoRegion current = geoRegionMapper.findEnabledById(id);
            if (current == null) {
                tieredCache.putNegative(GeoCacheKeys.region(id));
                tieredCache.putNegative(key);
                throw new BizException(ErrorCode.REGION_NOT_FOUND);
            }
            tieredCache.put(GeoCacheKeys.region(id), current, cacheSettings.regionTtl());
            List<Long> ids = PathUtil.parsePathIds(current.getPath());
            if (ids.isEmpty()) {
                return Collections.singletonList(current);
            }
            List<GeoRegion> regions = geoRegionMapper.listByIds(ids);
            return regions == null ? Collections.emptyList() : regions;
        });
        if (list == null) {
            throw new BizException(ErrorCode.REGION_NOT_FOUND);
        }
        return list;
    }

    /**
     * 加载子树节点（depth 缺省取 {@code platform.geo.cache.tree-default-depth}，默认 3；
     * 深度 4/5 需显式传 depth 或指定 rootId；国家级树 depth 封顶见 {@code platform.geo.cache.tree-country-max-depth}）。
     *
     * @param countryCode 国家 ISO2
     * @param rootId      根节点，可空（空=国家级）
     * @param depth       深度 1~5，可空
     * @return 根节点 + 扁平子树节点
     */
    public TreeLoadResult loadTreeNodes(String countryCode, Long rootId, Integer depth) {
        if (!StringUtils.hasText(countryCode) || countryCode.trim().length() != 2) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        String code = countryCode.trim().toUpperCase();
        int depthRaw = depth == null ? cacheSettings.treeDefaultDepth() : depth;
        if (depthRaw < 1 || depthRaw > 5) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        // 国家级根：depth 超过配置封顶，缓存键使用封顶后的值，避免同请求不同键
        int countryMaxDepth = cacheSettings.treeCountryMaxDepth();
        boolean countryRoot = rootId == null || rootId <= 0;
        final int effectiveDepth = (countryRoot && depthRaw > countryMaxDepth) ? countryMaxDepth : depthRaw;
        String key = GeoCacheKeys.tree(code, rootId, effectiveDepth);
        TreeLoadResult result = tieredCache.get(key, TREE_RESULT, cacheSettings.treeTtl(), () -> {
            log.info("L3 load tree nodes, countryCode={}, rootId={}, depth={}", code, rootId, effectiveDepth);
            GeoRegion root;
            /*
             * 1) 定树根：
             * - 传了 rootId：按 ID 取启用节点，且必须属于本次 countryCode（防跨国串树 / 越权拼参）
             * - 未传 rootId：按 ISO2 找 level=1 的国家节点作为根
             * miss 写负缓存，避免错误 ID/错误国家码反复打 DB
             */
            if (!countryRoot) {
                root = geoRegionMapper.findEnabledById(rootId);
                if (root == null || !code.equalsIgnoreCase(root.getCountryCode())) {
                    tieredCache.putNegative(key);
                    throw new BizException(ErrorCode.REGION_NOT_FOUND);
                }
            } else {
                root = geoRegionMapper.findCountryByCode(code);
                if (root == null) {
                    tieredCache.putNegative(key);
                    throw new BizException(ErrorCode.COUNTRY_NOT_FOUND);
                }
            }
            /*
             * 2) 深度封顶（双保险）：
             * 入口已对「无 rootId」压到 tree-country-max-depth；
             * 这里再拦一层：即便带了 rootId 但节点实际仍是 level=1（国家），
             * 仍按同一配置封顶。省/市等非国家级根可用到 depth=5。
             */
            int depthUse = effectiveDepth;
            int countryCap = cacheSettings.treeCountryMaxDepth();
            if (root.getLevel() != null && root.getLevel() == 1 && depthUse > countryCap) {
                depthUse = countryCap;
            }
            // 根节点顺便暖 region 缓存，后续 path/children 可少打一次库
            tieredCache.put(GeoCacheKeys.region(root.getId()), root, cacheSettings.regionTtl());
            /*
             * 3) 用「最大 level」表达深度，而不是递归 N 次：
             * depth=1 → 只要根；depth=3 且根为 L1 → maxLevel=3（国+省+市）
             * SQL：path LIKE '根path%' AND level<=maxLevel，一次查出扁平列表再在内存组树
             */
            int maxLevel = root.getLevel() + depthUse - 1;
            /*
             * 4) 行数硬顶（platform.geo.cache.tree-max-rows）：
             * 多取一行做截断探测（LIMIT maxRows+1）：超过 maxRows 才拒绝，恰好 maxRows 行合法放行，
             * 避免「正好等于上限」被误判为截断。
             */
            int maxRows = cacheSettings.treeMaxRows();
            int probeRows = maxRows >= Integer.MAX_VALUE ? Integer.MAX_VALUE : maxRows + 1;
            List<GeoRegion> nodes = geoRegionMapper.listSubtree(code, root.getPath(), maxLevel, probeRows);
            if (nodes != null && nodes.size() > maxRows) {
                log.warn("tree result hit maxRows={}, countryCode={}, rootId={}, depth={}",
                        maxRows, code, rootId, depthUse);
                // 短 TTL 缓存 oversized 标记，避免反复打重 SQL；错误码仍由外层抛 PARAM_INVALID
                tieredCache.put(key, TreeLoadResult.oversized(root), cacheSettings.negativeTtl());
                throw new BizException(ErrorCode.PARAM_INVALID);
            }
            return new TreeLoadResult(root, nodes == null ? List.of() : nodes, false);
        });
        if (result == null) {
            throw new BizException(countryRoot ? ErrorCode.COUNTRY_NOT_FOUND : ErrorCode.REGION_NOT_FOUND);
        }
        if (result.oversized()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return result;
    }

    /**
     * 国家维度前缀搜索（短 TTL 缓存：默认 2 分钟）。
     * <p>搜索 SQL 为 3 路前缀 UNION，直接打 10M 行主表成本高；按「国家+层级+条数+关键词」缓存，
     * 空结果走短负缓存（30s）。写操作后由 {@link #evictAfterMutation} 清该国 search:* 与本地 L1。</p>
     *
     * @param keyword     关键词前缀
     * @param countryCode 国家 ISO2
     * @param level       层级过滤，可空
     * @param limit       条数上限
     * @return 命中列表，不会为 null
     */
    /**
     * 词边界宽松搜索（仅 L2/L3，公共搜索在前缀无结果时兜底；不缓存，命中率低）。
     * 例：ID "Denpasar" → "Kota Denpasar"、"Jakarta Selatan" → "Kota Administrasi Jakarta Selatan"。
     */
    public List<GeoRegion> searchLoose(String keyword, String countryCode, int limit) {
        String cc = countryCode == null ? "" : countryCode.trim().toUpperCase();
        String kw = keyword == null ? "" : keyword.trim();
        if (kw.length() < 2) {
            return Collections.emptyList();
        }
        List<GeoRegion> rows = geoRegionMapper.searchLoose(kw, cc, limit);
        return rows == null ? Collections.emptyList() : rows;
    }

    public List<GeoRegion> search(String keyword, String countryCode, Integer level, int limit) {
        String cc = countryCode == null ? "" : countryCode.trim().toUpperCase();
        String kw = keyword == null ? "" : keyword.trim();
        String key = GeoCacheKeys.search(cc, level, kw, limit);
        List<GeoRegion> hits = tieredCache.get(key, REGION_LIST, GeoCacheKeys.L2_SEARCH_TTL, () -> {
            log.info("L3 load search, countryCode={}, level={}, limit={}, keywordLen={}",
                    cc, level, limit, kw.length());
            List<GeoRegion> rows = geoRegionMapper.search(kw, cc, level, limit);
            return rows == null || rows.isEmpty() ? null : rows;
        });
        return hits == null ? Collections.emptyList() : hits;
    }

    /**
     * 按 ID 批量查询区划（直查 DB，供路径名组装补祖先）。
     *
     * @param ids 区划 ID 列表
     * @return 实体列表，不会为 null
     */
    public List<GeoRegion> listByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Collections.emptyList();
        }
        List<GeoRegion> list = geoRegionMapper.listByIds(ids);
        return list == null ? Collections.emptyList() : list;
    }

    /**
     * 批量统计各父节点下启用子节点数。
     *
     * @param parentIds 父节点 ID 列表
     * @return parentId → 子节点数
     */
    public Map<Long, Integer> countChildren(List<Long> parentIds) {
        if (parentIds == null || parentIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Map<String, Object>> rows = geoRegionMapper.countChildrenByParentIds(parentIds);
        if (rows == null || rows.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Long, Integer> map = new HashMap<>();
        for (Map<String, Object> row : rows) {
            Object pid = row.get("parentId");
            Object cnt = row.get("cnt");
            if (pid == null || cnt == null) {
                continue;
            }
            map.put(((Number) pid).longValue(), ((Number) cnt).intValue());
        }
        return map;
    }

    /**
     * 优先返回「下一层级」子节点；若无下一层数据则回退全部直属子。
     *
     * @param parent 父节点
     * @param all    直属子列表
     * @return 过滤后的子列表
     */
    public List<GeoRegion> preferNextLevel(GeoRegion parent, List<GeoRegion> all) {
        if (parent == null || parent.getLevel() == null || all == null || all.isEmpty()) {
            return all == null ? Collections.emptyList() : all;
        }
        int next = parent.getLevel() + 1;
        List<GeoRegion> filtered = new ArrayList<>();
        for (GeoRegion r : all) {
            if (r.getLevel() != null && r.getLevel() == next) {
                filtered.add(r);
            }
        }
        return filtered.isEmpty() ? all : filtered;
    }

    /**
     * 按主键查启用区划（走三级缓存）。
     *
     * @param id 区划 ID
     * @return 实体；不存在或非法 ID 返回 null（负缓存命中亦为 null）
     */
    public GeoRegion findEnabledById(Long id) {
        if (id == null || id <= 0) {
            return null;
        }
        return tieredCache.get(GeoCacheKeys.region(id), REGION, cacheSettings.regionTtl(), () -> {
            log.info("L3 load region, id={}", id);
            return geoRegionMapper.findEnabledById(id);
        });
    }

    /**
     * 主数据变更后失效相关缓存键（GEO-002）。
     *
     * @param regionId    变更的区划 ID，可空
     * @param parentId    父节点 ID，可空
     * @param countryCode 国家码，可空
     */
    public void evictAfterMutation(Long regionId, Long parentId, String countryCode) {
        if (regionId != null && regionId > 0) {
            tieredCache.evict(GeoCacheKeys.region(regionId));
            tieredCache.evict(GeoCacheKeys.path(regionId));
        }
        if (parentId != null && parentId > 0) {
            tieredCache.evict(GeoCacheKeys.children(parentId));
            tieredCache.evict(GeoCacheKeys.region(parentId));
        }
        tieredCache.evict(GeoCacheKeys.countries(null));
        tieredCache.evict(GeoCacheKeys.countries(""));
        if (StringUtils.hasText(countryCode)) {
            String code = countryCode.trim().toUpperCase();
            // 搜索缓存按国家维度短存（含关键词维度，无法精确枚举）：清该国 Redis search:* 并清本地 L1
            tieredCache.clearRedisByPatterns(Collections.singletonList(GeoCacheKeys.searchCountryPattern(code)), false);
            tieredCache.invalidateLocalAll();
            for (int depth = 1; depth <= 5; depth++) {
                tieredCache.evict(GeoCacheKeys.tree(code, 0L, depth));
                if (regionId != null && regionId > 0) {
                    tieredCache.evict(GeoCacheKeys.tree(code, regionId, depth));
                }
                if (parentId != null && parentId > 0) {
                    tieredCache.evict(GeoCacheKeys.tree(code, parentId, depth));
                }
            }
        }
    }

    /**
     * 子树加载结果：根节点 + 扁平节点列表（含根）。
     */
    public record TreeLoadResult(GeoRegion root, List<GeoRegion> nodes, boolean oversized)
            implements java.io.Serializable {

        public TreeLoadResult {
            nodes = nodes == null ? List.of() : List.copyOf(nodes);
        }

        public TreeLoadResult(GeoRegion root, List<GeoRegion> nodes) {
            this(root, nodes, false);
        }

        public static TreeLoadResult oversized(GeoRegion root) {
            return new TreeLoadResult(root, List.of(), true);
        }

        public GeoRegion getRoot() {
            return root;
        }

        public List<GeoRegion> getNodes() {
            return nodes;
        }

        public boolean isOversized() {
            return oversized;
        }
    }
}
