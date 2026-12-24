package com.caopan.platform.geo.service.support;

import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.geo.cache.TieredCache;
import com.caopan.platform.geo.config.runtime.EffectiveCacheSettings;
import com.caopan.platform.geo.config.runtime.EffectiveConfigRegistry;
import com.caopan.platform.geo.entity.GeoRegion;
import com.caopan.platform.geo.mapper.GeoCountryMapper;
import com.caopan.platform.geo.mapper.GeoRegionMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GeoDataCacheTest {

    @Mock
    private GeoCountryMapper geoCountryMapper;
    @Mock
    private GeoRegionMapper geoRegionMapper;

    private TieredCache tieredCache;
    private GeoDataCache geoDataCache;

    @BeforeEach
    void setUp() {
        tieredCache = new TieredCache(
                Caffeine.newBuilder().maximumSize(1000).build(),
                null,
                new ObjectMapper(),
                false,
                Duration.ofSeconds(30));
        EffectiveConfigRegistry registry = new EffectiveConfigRegistry();
        Map<String, String> m = new HashMap<>();
        m.put("platform.geo.cache.redis-enabled", "true");
        m.put("platform.geo.cache.jitter-seconds", "0");
        m.put("platform.geo.cache.negative-ttl-seconds", "30");
        m.put("platform.geo.cache.tree-max-rows", "100");
        m.put("platform.geo.cache.tree-default-depth", "3");
        m.put("platform.geo.cache.tree-country-max-depth", "4");
        m.put("platform.geo.cache.countries-ttl-hours", "24");
        m.put("platform.geo.cache.children-ttl-hours", "24");
        m.put("platform.geo.cache.path-ttl-hours", "24");
        m.put("platform.geo.cache.region-ttl-hours", "24");
        m.put("platform.geo.cache.tree-ttl-hours", "12");
        registry.replaceAll(m, Set.of());
        geoDataCache = new GeoDataCache(
                geoCountryMapper, geoRegionMapper, tieredCache, new EffectiveCacheSettings(registry));
    }

    @Test
    void listChildren_parentMissing_throwsAndNegativeCaches() {
        when(geoRegionMapper.findEnabledById(99L)).thenReturn(null);

        BizException first = assertThrows(BizException.class, () -> geoDataCache.listChildren(99L));
        assertEquals(ErrorCode.PARENT_NOT_FOUND.getCode(), first.getCode());

        BizException second = assertThrows(BizException.class, () -> geoDataCache.listChildren(99L));
        assertEquals(ErrorCode.PARENT_NOT_FOUND.getCode(), second.getCode());
        // 负缓存后不再打 DB
        verify(geoRegionMapper, times(1)).findEnabledById(99L);
    }

    @Test
    void listChildren_ok() {
        GeoRegion parent = region(1L, 1, "VN", "/1/");
        GeoRegion child = region(2L, 2, "VN", "/1/2/");
        when(geoRegionMapper.findEnabledById(1L)).thenReturn(parent);
        when(geoRegionMapper.listByParentId(1L)).thenReturn(List.of(child));

        List<GeoRegion> list = geoDataCache.listChildren(1L);
        assertEquals(1, list.size());
        assertEquals(2L, list.get(0).getId());
    }

    @Test
    void loadTreeNodes_invalidDepth() {
        BizException ex = assertThrows(BizException.class,
                () -> geoDataCache.loadTreeNodes("VN", null, 0));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), ex.getCode());
    }

    @Test
    void loadTreeNodes_countryRootCapsDepthAndLoads() {
        GeoRegion root = region(1L, 1, "VN", "/1/");
        when(geoRegionMapper.findCountryByCode("VN")).thenReturn(root);
        when(geoRegionMapper.listSubtree(eq("VN"), eq("/1/"), eq(4), eq(101)))
                .thenReturn(List.of(root));

        // depth=5 国家级应封顶为 4，并按 depth=4 缓存键加载（maxLevel=1+4-1=4）
        GeoDataCache.TreeLoadResult result = geoDataCache.loadTreeNodes("VN", null, 5);
        assertEquals(1L, result.getRoot().getId());
        verify(geoRegionMapper).listSubtree("VN", "/1/", 4, 101);
    }

    @Test
    void loadTreeNodes_nullDepth_usesConfiguredDefaultDepth() {
        GeoRegion root = region(1L, 1, "VN", "/1/");
        when(geoRegionMapper.findCountryByCode("VN")).thenReturn(root);
        // 未传 depth → tree-default-depth=3 → maxLevel = 1+3-1 = 3；maxRows=100 → 探测 LIMIT 101
        when(geoRegionMapper.listSubtree(eq("VN"), eq("/1/"), eq(3), eq(101)))
                .thenReturn(List.of(root));

        GeoDataCache.TreeLoadResult result = geoDataCache.loadTreeNodes("VN", null, null);
        assertEquals(1L, result.getRoot().getId());
        verify(geoRegionMapper).listSubtree("VN", "/1/", 3, 101);
    }

    @Test
    void loadTreeNodes_rootIdAllowsDepth5BeyondCountryCap() {
        GeoRegion province = region(20000000L, 2, "VN", "/1/20000000/");
        when(geoRegionMapper.findEnabledById(20000000L)).thenReturn(province);
        // 指定 rootId=L2 时可用 depth=5（maxLevel=6 由 SQL 层按实际层级收敛），不受国家级 depth 4 封顶限制
        when(geoRegionMapper.listSubtree(eq("VN"), eq("/1/20000000/"), eq(6), eq(101)))
                .thenReturn(List.of(province));

        GeoDataCache.TreeLoadResult result = geoDataCache.loadTreeNodes("VN", 20000000L, 5);
        assertEquals(20000000L, result.getRoot().getId());
        verify(geoRegionMapper).listSubtree("VN", "/1/20000000/", 6, 101);
    }

    @Test
    void loadTreeNodes_hitMaxRows_rejects() {
        GeoRegion root = region(1L, 1, "VN", "/1/");
        when(geoRegionMapper.findCountryByCode("VN")).thenReturn(root);
        // 多取一行探测：maxRows=100 → LIMIT 101，拿到 101 行说明超限
        when(geoRegionMapper.listSubtree(eq("VN"), eq("/1/"), eq(2), eq(101)))
                .thenReturn(Collections.nCopies(101, root));

        BizException ex = assertThrows(BizException.class,
                () -> geoDataCache.loadTreeNodes("VN", null, 2));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), ex.getCode());
        verify(geoRegionMapper).listSubtree("VN", "/1/", 2, 101);
    }

    @Test
    void loadTreeNodes_exactMaxRows_isAllowed() {
        GeoRegion root = region(1L, 1, "VN", "/1/");
        when(geoRegionMapper.findCountryByCode("VN")).thenReturn(root);
        // 恰好 maxRows=100 行不再误判截断（LIMIT 101 只返回 100 行）
        when(geoRegionMapper.listSubtree(eq("VN"), eq("/1/"), eq(2), eq(101)))
                .thenReturn(Collections.nCopies(100, root));

        GeoDataCache.TreeLoadResult result = geoDataCache.loadTreeNodes("VN", null, 2);
        assertEquals(1L, result.getRoot().getId());
        assertEquals(100, result.getNodes().size());
    }

    @Test
    void search_cachesResultAndHitsL1() {
        GeoRegion hit = region(3L, 3, "VN", "/1/2/3/");
        when(geoRegionMapper.search("Ha", "VN", null, 20)).thenReturn(List.of(hit));

        List<GeoRegion> first = geoDataCache.search("Ha", "VN", null, 20);
        awaitLocalWarm();
        List<GeoRegion> second = geoDataCache.search("Ha", "VN", null, 20);

        assertEquals(1, first.size());
        assertEquals(1, second.size());
        verify(geoRegionMapper, times(1)).search("Ha", "VN", null, 20);
    }

    @Test
    void search_emptyResultNegativeCached() {
        when(geoRegionMapper.search("zz", "VN", null, 20)).thenReturn(Collections.emptyList());

        assertTrue(geoDataCache.search("zz", "VN", null, 20).isEmpty());
        assertTrue(geoDataCache.search("zz", "VN", null, 20).isEmpty());
        verify(geoRegionMapper, times(1)).search("zz", "VN", null, 20);
    }

    @Test
    void loadTreeNodes_countryMissing_negativeCache() {
        when(geoRegionMapper.findCountryByCode("ZZ")).thenReturn(null);
        BizException first = assertThrows(BizException.class,
                () -> geoDataCache.loadTreeNodes("ZZ", null, 2));
        assertEquals(ErrorCode.COUNTRY_NOT_FOUND.getCode(), first.getCode());

        assertThrows(BizException.class, () -> geoDataCache.loadTreeNodes("ZZ", null, 2));
        verify(geoRegionMapper, times(1)).findCountryByCode("ZZ");
    }

    @Test
    void loadTreeNodes_rootMismatch_regionNotFound() {
        when(geoRegionMapper.findEnabledById(9L)).thenReturn(null);
        BizException ex = assertThrows(BizException.class,
                () -> geoDataCache.loadTreeNodes("VN", 9L, 2));
        assertEquals(ErrorCode.REGION_NOT_FOUND.getCode(), ex.getCode());
        verify(geoRegionMapper, times(0)).findCountryByCode(anyString());
        verify(geoRegionMapper, times(0)).listSubtree(anyString(), anyString(), anyInt(), anyInt());
    }

    /** L1 回填是虚拟线程异步；轮询等待避免测试竞态。 */
    private void awaitLocalWarm() {
        long deadline = System.currentTimeMillis() + 2000L;
        while (tieredCache.localEstimatedSize() == 0 && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(5L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static GeoRegion region(long id, int level, String country, String path) {
        GeoRegion r = new GeoRegion();
        r.setId(id);
        r.setLevel(level);
        r.setCountryCode(country);
        r.setPath(path);
        r.setParentId(level == 1 ? 0L : 1L);
        r.setName("n" + id);
        return r;
    }
}
