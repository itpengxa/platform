package com.caopan.platform.geo.service.impl;

import com.caopan.platform.api.vo.PostalCodeVO;
import com.caopan.platform.api.vo.RegionSearchVO;
import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.geo.entity.GeoCountry;
import com.caopan.platform.geo.entity.GeoPostalCode;
import com.caopan.platform.geo.entity.GeoRegion;
import com.caopan.platform.geo.service.support.GeoDataCache;
import com.caopan.platform.geo.service.support.GeoPostalCodeCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GeoServiceImplTest {

    @Mock
    private GeoDataCache geoDataCache;
    @Mock
    private GeoPostalCodeCache geoPostalCodeCache;

    @InjectMocks
    private GeoServiceImpl geoService;

    @Test
    void listCountries_rejectsWildcardKeyword() {
        BizException ex = assertThrows(BizException.class,
                () -> geoService.listCountries("zh", "Vi%"));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), ex.getCode());
        verify(geoDataCache, never()).listCountries(anyString());
    }

    @Test
    void listCountries_ok() {
        GeoCountry c = new GeoCountry();
        c.setId(1L);
        c.setIso2("VN");
        c.setName("Vietnam");
        c.setNameEn("Vietnam");
        c.setNameCh("越南");
        when(geoDataCache.listCountries(null)).thenReturn(List.of(c));

        assertEquals(1, geoService.listCountries("zh", null).size());
        assertEquals("越南", geoService.listCountries("zh", null).get(0).getDisplayName());
    }

    @Test
    void listChildren_invalidParentId() {
        assertThrows(BizException.class, () -> geoService.listChildren(null, "en"));
        assertThrows(BizException.class, () -> geoService.listChildren(0L, "en"));
    }

    @Test
    void search_requiresCountryAndMinKeyword() {
        assertThrows(BizException.class, () -> geoService.search("a", "VN", null, 20, "en"));
        assertThrows(BizException.class, () -> geoService.search("Ha", null, null, 20, "en"));
        assertThrows(BizException.class, () -> geoService.search("Ha%", "VN", null, 20, "en"));
        assertThrows(BizException.class, () -> geoService.search("Hanoi", "VN", null, 0, "en"));
        verify(geoDataCache, never()).search(anyString(), anyString(), isNull(), anyInt());
    }

    @Test
    void search_ok() {
        GeoRegion hit = new GeoRegion();
        hit.setId(3L);
        hit.setPath("/1/2/3/");
        hit.setName("Hanoi");
        hit.setNameEn("Hanoi");
        hit.setNameCh("河内");
        hit.setCountryCode("VN");
        hit.setLevel(3);
        when(geoDataCache.search(eq("Ha"), eq("VN"), isNull(), eq(20))).thenReturn(List.of(hit));
        when(geoDataCache.listByIds(List.of(1L, 2L, 3L))).thenReturn(Collections.emptyList());
        when(geoDataCache.countChildren(org.mockito.ArgumentMatchers.anyList()))
                .thenReturn(Collections.emptyMap());

        assertEquals(1, geoService.search("Ha", "vn", null, null, "en").size());
    }

    @Test
    void search_emptyPrefixFallsBackToLooseWordMatch() {
        GeoRegion hit = new GeoRegion();
        hit.setId(30210871L);
        hit.setPath("/102/20009711/30210871/");
        hit.setName("Kota Denpasar");
        hit.setNameEn("KOTA DENPASAR");
        hit.setCountryCode("ID");
        hit.setLevel(3);
        when(geoDataCache.search(eq("Denpasar"), eq("ID"), eq(3), eq(20))).thenReturn(Collections.emptyList());
        when(geoDataCache.searchLoose("Denpasar", "ID", 20)).thenReturn(List.of(hit));
        when(geoDataCache.listByIds(anyList())).thenReturn(Collections.emptyList());
        when(geoDataCache.countChildren(anyList())).thenReturn(Collections.emptyMap());

        List<RegionSearchVO> result = geoService.search("Denpasar", "id", 3, 20, "zh");

        assertEquals(1, result.size());
        assertEquals("Kota Denpasar", result.get(0).getName());
    }

    @Test
    void getPath_invalidId() {
        assertThrows(BizException.class, () -> geoService.getPath(-1L, "en"));
    }

    @Test
    void lookupPostalCodes_invalidParams() {
        assertThrows(BizException.class, () -> geoService.lookupPostalCodes("VN", null, null, 20));
        assertThrows(BizException.class, () -> geoService.lookupPostalCodes("VN", "a", null, 20));
        assertThrows(BizException.class, () -> geoService.lookupPostalCodes("VN", "Hanoi", null, 0));
        assertThrows(BizException.class, () -> geoService.lookupPostalCodes("VN", "Hanoi", null, 101));
        assertThrows(BizException.class, () -> geoService.lookupPostalCodes("VN", "Ha%", null, 20));
        assertThrows(BizException.class, () -> geoService.lookupPostalCodes("VN", "Hanoi", 0L, 20));
        assertThrows(BizException.class, () -> geoService.lookupPostalCodes("V", "Hanoi", null, 20));
        verify(geoDataCache, never()).listCountries(any());
        verify(geoPostalCodeCache, never()).searchByCity(anyString(), anyString(), any(), anyInt());
    }

    @Test
    void lookupPostalCodes_countryNotFound() {
        when(geoDataCache.listCountries(null)).thenReturn(Collections.emptyList());
        BizException ex = assertThrows(BizException.class,
                () -> geoService.lookupPostalCodes("ZZ", "Hanoi", null, 20));
        assertEquals(ErrorCode.COUNTRY_NOT_FOUND.getCode(), ex.getCode());
    }

    @Test
    void lookupPostalCodes_byCity_ok() {
        when(geoDataCache.listCountries(null)).thenReturn(List.of(country("VN")));
        GeoPostalCode row = postal("VN", "11120", "Phường Ba Đình", "Thành phố Hà Nội");
        row.setRegionId(30000000L);
        row.setProvinceRegionId(20000000L);
        when(geoPostalCodeCache.searchByCity("VN", "badinh", null, 20)).thenReturn(List.of(row));

        List<PostalCodeVO> list = geoService.lookupPostalCodes("vn", " Phường Ba Đình ", null, null);

        assertEquals(1, list.size());
        assertEquals("11120", list.get(0).getPostalCode());
        assertEquals("Phường Ba Đình", list.get(0).getCityName());
        assertEquals(30000000L, list.get(0).getRegionId());
        assertEquals("VN_DIACHI_2026", list.get(0).getSource());
        verify(geoPostalCodeCache).searchByCity("VN", "badinh", null, 20);
    }

    @Test
    void lookupPostalCodes_byCity_admin2Mapped() {
        when(geoDataCache.listCountries(null)).thenReturn(List.of(country("ID")));
        GeoPostalCode row = postal("ID", "80114", "Dauh Puri Kelod", "Provinsi Bali");
        row.setAdmin2Name("Kota Denpasar");
        when(geoPostalCodeCache.searchByCity("ID", "denpasar", null, 20)).thenReturn(List.of(row));

        List<PostalCodeVO> list = geoService.lookupPostalCodes("id", "Denpasar", null, 20);

        assertEquals(1, list.size());
        assertEquals("80114", list.get(0).getPostalCode());
        assertEquals("Kota Denpasar", list.get(0).getAdmin2Name());
        assertEquals("Provinsi Bali", list.get(0).getProvinceName());
    }

    @Test
    void lookupPostalCodes_byCity_citySuffixAlt() {
        when(geoDataCache.listCountries(null)).thenReturn(List.of(country("VN")));
        when(geoPostalCodeCache.searchByCity("VN", "hochiminhcity", "hochiminh", 5)).thenReturn(List.of());

        assertEquals(0, geoService.lookupPostalCodes("VN", "Ho Chi Minh City", null, 5).size());
        verify(geoPostalCodeCache).searchByCity("VN", "hochiminhcity", "hochiminh", 5);
    }

    @Test
    void lookupPostalCodes_byRegionL3_ok() {
        when(geoDataCache.listCountries(null)).thenReturn(List.of(country("VN")));
        GeoRegion l3 = region(30000000L, 20000000L, 3, "VN");
        when(geoDataCache.findEnabledById(30000000L)).thenReturn(l3);
        when(geoPostalCodeCache.listByRegion("VN", 30000000L, 20))
                .thenReturn(List.of(postal("VN", "11120", "Phường Ba Đình", "Thành phố Hà Nội")));

        List<PostalCodeVO> list = geoService.lookupPostalCodes("VN", null, 30000000L, 20);

        assertEquals(1, list.size());
        assertEquals("11120", list.get(0).getPostalCode());
        verify(geoPostalCodeCache, never()).searchByCity(anyString(), anyString(), any(), anyInt());
    }

    @Test
    void lookupPostalCodes_byRegionL4_inheritsL3() {
        when(geoDataCache.listCountries(null)).thenReturn(List.of(country("VN")));
        GeoRegion l4 = region(40000001L, 30000005L, 4, "VN");
        GeoRegion l3 = region(30000005L, 20000011L, 3, "VN");
        when(geoDataCache.findEnabledById(40000001L)).thenReturn(l4);
        when(geoDataCache.findEnabledById(30000005L)).thenReturn(l3);
        when(geoPostalCodeCache.listByRegion("VN", 40000001L, 20)).thenReturn(List.of());
        when(geoPostalCodeCache.listByRegion("VN", 30000005L, 20))
                .thenReturn(List.of(postal("VN", "11210", "Phường Phú Thượng", "Thành phố Hà Nội")));

        List<PostalCodeVO> list = geoService.lookupPostalCodes("VN", null, 40000001L, 20);

        assertEquals(1, list.size());
        assertEquals("11210", list.get(0).getPostalCode());
        verify(geoPostalCodeCache, never()).searchByCity(anyString(), anyString(), any(), anyInt());
    }

    @Test
    void lookupPostalCodes_byRegionL2_fallbackByName() {
        when(geoDataCache.listCountries(null)).thenReturn(List.of(country("US")));
        GeoRegion l2 = region(20000001L, 1L, 2, "US");
        l2.setName("California");
        l2.setNameEn("California");
        when(geoDataCache.findEnabledById(20000001L)).thenReturn(l2);
        when(geoPostalCodeCache.listByProvinceRegion("US", 20000001L, 20)).thenReturn(List.of());
        when(geoPostalCodeCache.listByProvinceName("US", "california", 20))
                .thenReturn(List.of(postal("US", "90001", "Los Angeles", "California")));

        List<PostalCodeVO> list = geoService.lookupPostalCodes("US", null, 20000001L, 20);

        assertEquals(1, list.size());
        assertEquals("90001", list.get(0).getPostalCode());
        verify(geoPostalCodeCache, never()).searchByCity(anyString(), anyString(), any(), anyInt());
    }

    @Test
    void lookupPostalCodes_byRegionL4_directBindingFirst() {
        when(geoDataCache.listCountries(null)).thenReturn(List.of(country("US")));
        GeoRegion l4 = region(32000001L, 30000001L, 4, "US");
        when(geoDataCache.findEnabledById(32000001L)).thenReturn(l4);
        when(geoPostalCodeCache.listByRegion("US", 32000001L, 20))
                .thenReturn(List.of(postal("US", "10001", "New York", "New York")));

        List<PostalCodeVO> list = geoService.lookupPostalCodes("US", null, 32000001L, 20);

        assertEquals(1, list.size());
        assertEquals("10001", list.get(0).getPostalCode());
        verify(geoPostalCodeCache, never()).listByRegion("US", 30000001L, 20);
    }

    @Test
    void lookupPostalCodes_byRegionL3_subtreeFallback() {
        when(geoDataCache.listCountries(null)).thenReturn(List.of(country("US")));
        GeoRegion l3 = region(30000001L, 20000001L, 3, "US");
        l3.setName("Los Angeles County");
        l3.setPath("/233/20006453/30000001/");
        when(geoDataCache.findEnabledById(30000001L)).thenReturn(l3);
        when(geoPostalCodeCache.listByRegion("US", 30000001L, 20)).thenReturn(List.of());
        when(geoPostalCodeCache.searchByCity("US", "losangelescounty", null, 20)).thenReturn(List.of());
        when(geoPostalCodeCache.listBySubtree("US", 30000001L, "/233/20006453/30000001/", 20))
                .thenReturn(List.of(postal("US", "90001", "Los Angeles", "California")));

        List<PostalCodeVO> list = geoService.lookupPostalCodes("US", null, 30000001L, 20);

        assertEquals(1, list.size());
        assertEquals("90001", list.get(0).getPostalCode());
        verify(geoPostalCodeCache).listBySubtree("US", 30000001L, "/233/20006453/30000001/", 20);
    }

    @Test
    void lookupPostalCodes_byRegionL2_subtreeFallback() {
        when(geoDataCache.listCountries(null)).thenReturn(List.of(country("US")));
        GeoRegion l2 = region(20000001L, 1L, 2, "US");
        l2.setName("California");
        l2.setPath("/233/20000001/");
        when(geoDataCache.findEnabledById(20000001L)).thenReturn(l2);
        when(geoPostalCodeCache.listByProvinceRegion("US", 20000001L, 20)).thenReturn(List.of());
        when(geoPostalCodeCache.listByProvinceName("US", "california", 20)).thenReturn(List.of());
        when(geoPostalCodeCache.listBySubtree("US", 20000001L, "/233/20000001/", 20))
                .thenReturn(List.of(postal("US", "90001", "Los Angeles", "California")));

        List<PostalCodeVO> list = geoService.lookupPostalCodes("US", null, 20000001L, 20);

        assertEquals(1, list.size());
        assertEquals("90001", list.get(0).getPostalCode());
    }

    @Test
    void lookupPostalCodes_byRegionL5_inheritsL4Parent() {
        when(geoDataCache.listCountries(null)).thenReturn(List.of(country("CN")));
        GeoRegion l5 = region(50000001L, 40000001L, 5, "CN");
        GeoRegion l4 = region(40000001L, 30000001L, 4, "CN");
        when(geoDataCache.findEnabledById(50000001L)).thenReturn(l5);
        when(geoDataCache.findEnabledById(40000001L)).thenReturn(l4);
        when(geoPostalCodeCache.listByRegion("CN", 50000001L, 20)).thenReturn(List.of());
        when(geoPostalCodeCache.listByRegion("CN", 40000001L, 20))
                .thenReturn(List.of(postal("CN", "100010", "东华门街道", "北京市")));

        List<PostalCodeVO> list = geoService.lookupPostalCodes("CN", null, 50000001L, 20);

        assertEquals(1, list.size());
        assertEquals("100010", list.get(0).getPostalCode());
        verify(geoPostalCodeCache).listByRegion("CN", 40000001L, 20);
        verify(geoPostalCodeCache, never()).listByRegion("CN", 30000001L, 20);
    }

    @Test
    void lookupPostalCodes_regionNotFound_orCrossCountry() {
        when(geoDataCache.listCountries(null)).thenReturn(List.of(country("VN")));
        when(geoDataCache.findEnabledById(999L)).thenReturn(null);
        BizException ex = assertThrows(BizException.class,
                () -> geoService.lookupPostalCodes("VN", null, 999L, 20));
        assertEquals(ErrorCode.REGION_NOT_FOUND.getCode(), ex.getCode());

        GeoRegion usNode = region(123456L, 1L, 3, "US");
        when(geoDataCache.findEnabledById(123456L)).thenReturn(usNode);
        BizException cross = assertThrows(BizException.class,
                () -> geoService.lookupPostalCodes("VN", null, 123456L, 20));
        assertEquals(ErrorCode.REGION_NOT_FOUND.getCode(), cross.getCode());
    }

    private static GeoCountry country(String iso2) {
        GeoCountry c = new GeoCountry();
        c.setIso2(iso2);
        return c;
    }

    private static GeoRegion region(Long id, Long parentId, int level, String countryCode) {
        GeoRegion r = new GeoRegion();
        r.setId(id);
        r.setParentId(parentId);
        r.setLevel(level);
        r.setCountryCode(countryCode);
        r.setName("node-" + id);
        return r;
    }

    private static GeoPostalCode postal(String cc, String code, String city, String province) {
        GeoPostalCode p = new GeoPostalCode();
        p.setCountryCode(cc);
        p.setPostalCode(code);
        p.setCityName(city);
        p.setProvinceName(province);
        p.setSource("VN_DIACHI_2026");
        return p;
    }
}
