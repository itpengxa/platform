package com.caopan.platform.geo.report;

import com.caopan.platform.api.service.GeoService;
import com.caopan.platform.api.vo.PostalCodeVO;
import com.caopan.platform.api.vo.ReverseGeocodeVO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReversePostcodeEnrichTest {

    @Mock
    private GeoService geoService;

    private static PostalCodeVO postal(String code) {
        PostalCodeVO p = new PostalCodeVO();
        p.setPostalCode(code);
        return p;
    }

    @Test
    void enrichPostcodes_localMatchSetsAddressAndTopLevel() {
        ReverseGeocodeService svc = new ReverseGeocodeService(null, null, null, geoService, null);
        ReverseGeocodeVO vo = new ReverseGeocodeVO();
        vo.setAddress(new LinkedHashMap<>());
        ReverseGeocodeService.MatchWork match = new ReverseGeocodeService.MatchWork("DB_NEAREST");
        match.regionId = 30000000L;
        match.countryCode = "VN";
        match.matchedLevel = 3;
        when(geoService.lookupPostalCodes("VN", null, 30000000L, 20))
                .thenReturn(List.of(postal("11120"), postal("11121")));

        svc.enrichPostcodes(vo, match, null);

        assertEquals("11120", vo.getPostcode());
        assertEquals("11120", vo.getAddress().get("postcode"));
        assertEquals(List.of("11120", "11121"), vo.getPostcodes());
    }

    @Test
    void enrichPostcodes_skipsCountryLevelMatch() {
        ReverseGeocodeService svc = new ReverseGeocodeService(null, null, null, geoService, null);
        ReverseGeocodeVO vo = new ReverseGeocodeVO();
        vo.setAddress(new LinkedHashMap<>());
        ReverseGeocodeService.MatchWork match = new ReverseGeocodeService.MatchWork("OSM_STREET_UPWARD");
        match.regionId = 233L;
        match.countryCode = "US";
        match.matchedLevel = 1;

        svc.enrichPostcodes(vo, match, null);

        assertEquals(null, vo.getPostcode());
        assertTrue(vo.getPostcodes().isEmpty());
        verify(geoService, never()).lookupPostalCodes("US", null, 233L, 20);
    }
}
