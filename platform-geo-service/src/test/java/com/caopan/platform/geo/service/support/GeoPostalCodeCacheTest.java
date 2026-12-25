package com.caopan.platform.geo.service.support;

import com.caopan.platform.geo.cache.TieredCache;
import com.caopan.platform.geo.entity.GeoPostalCode;
import com.caopan.platform.geo.mapper.GeoPostalCodeMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 邮编缓存门面单测：L1 命中、空结果负缓存不重复打 DB。
 */
@ExtendWith(MockitoExtension.class)
class GeoPostalCodeCacheTest {

    @Mock
    private GeoPostalCodeMapper mapper;

    private TieredCache tieredCache;
    private GeoPostalCodeCache cache;

    @BeforeEach
    void setUp() {
        tieredCache = new TieredCache(
                Caffeine.newBuilder().maximumSize(1000).build(),
                null,
                new ObjectMapper(),
                false,
                Duration.ofSeconds(30));
        cache = new GeoPostalCodeCache(mapper, tieredCache);
    }

    @Test
    void searchByCity_cachesResultAndMiss() {
        GeoPostalCode row = new GeoPostalCode();
        row.setCountryCode("VN");
        row.setPostalCode("11120");
        row.setCityName("Phường Ba Đình");
        when(mapper.searchByCity("VN", "badinh", null, false, 20)).thenReturn(List.of(row));

        List<GeoPostalCode> first = cache.searchByCity("vn", "badinh", null, 20);
        awaitLocalWarm();
        List<GeoPostalCode> second = cache.searchByCity("VN", "badinh", null, 20);

        assertEquals(1, first.size());
        assertEquals(1, second.size());
        verify(mapper, times(1)).searchByCity("VN", "badinh", null, false, 20);
    }

    @Test
    void searchByCity_emptyResultNegativeCached() {
        when(mapper.searchByCity("VN", "nowhere", null, false, 20)).thenReturn(List.of());

        assertTrue(cache.searchByCity("VN", "nowhere", null, 20).isEmpty());
        assertTrue(cache.searchByCity("VN", "nowhere", null, 20).isEmpty());

        verify(mapper, times(1)).searchByCity("VN", "nowhere", null, false, 20);
    }

    @Test
    void searchByCity_inId_enablesAdmin2Ranking() {
        GeoPostalCode row = new GeoPostalCode();
        row.setCountryCode("ID");
        row.setPostalCode("80114");
        row.setCityName("Dauh Puri Kelod");
        row.setAdmin2Name("Kota Denpasar");
        when(mapper.searchByCity("ID", "denpasar", null, true, 20)).thenReturn(List.of(row));

        List<GeoPostalCode> rows = cache.searchByCity("id", "denpasar", null, 20);

        assertEquals(1, rows.size());
        assertEquals("Kota Denpasar", rows.get(0).getAdmin2Name());
        verify(mapper, times(1)).searchByCity("ID", "denpasar", null, true, 20);
    }

    @Test
    void listByRegion_usesRegionKeyAndCache() {
        GeoPostalCode row = new GeoPostalCode();
        row.setRegionId(30000000L);
        row.setPostalCode("11120");
        when(mapper.listByRegion(eq(30000000L), eq(10))).thenReturn(List.of(row));

        assertEquals(1, cache.listByRegion("VN", 30000000L, 10).size());
        awaitLocalWarm();
        assertEquals(1, cache.listByRegion("VN", 30000000L, 10).size());
        verify(mapper, times(1)).listByRegion(30000000L, 10);
    }

    @Test
    void listBySubtree_usesSubtreeKeyAndCache() {
        GeoPostalCode row = new GeoPostalCode();
        row.setRegionId(41235575L);
        row.setPostalCode("69945-000");
        when(mapper.listByRegionSubtree(eq("/31/20006235/30155764/"), eq(10))).thenReturn(List.of(row));

        assertEquals(1, cache.listBySubtree("br", 30155764L, "/31/20006235/30155764", 10).size());
        awaitLocalWarm();
        assertEquals(1, cache.listBySubtree("BR", 30155764L, "/31/20006235/30155764/", 10).size());
        verify(mapper, times(1)).listByRegionSubtree(eq("/31/20006235/30155764/"), eq(10));
        assertTrue(cache.listBySubtree("BR", 30155764L, "", 10).isEmpty());
    }

    @Test
    void listByProvinceName_usesProvinceNameKeyAndCache() {
        GeoPostalCode row = new GeoPostalCode();
        row.setCountryCode("US");
        row.setProvinceName("California");
        row.setPostalCode("90001");
        when(mapper.listByProvinceName(eq("US"), eq("california"), eq(10))).thenReturn(List.of(row));

        assertEquals(1, cache.listByProvinceName("us", "california", 10).size());
        awaitLocalWarm();
        assertEquals(1, cache.listByProvinceName("US", "california", 10).size());
        verify(mapper, times(1)).listByProvinceName("US", "california", 10);
    }

    /** L1 回填是虚拟线程异步；轮询等待，避免测试竞态。 */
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
}
