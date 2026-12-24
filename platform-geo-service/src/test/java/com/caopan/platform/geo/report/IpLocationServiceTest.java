package com.caopan.platform.geo.report;

import com.caopan.platform.api.service.GeoGeocodeService;
import com.caopan.platform.api.vo.IpLocationVO;
import com.caopan.platform.api.vo.ReverseGeocodeVO;
import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.geo.cache.TieredCache;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IpLocationServiceTest {

    @Mock
    private GeoIpClient geoIpClient;
    @Mock
    private GeoGeocodeService geoGeocodeService;

    private TieredCache tieredCache;
    private IpLocationService service;

    @BeforeEach
    void setUp() {
        tieredCache = new TieredCache(
                Caffeine.newBuilder().maximumSize(1000).build(),
                null, new ObjectMapper(), false, Duration.ofSeconds(30));
        service = new IpLocationService(geoIpClient, geoGeocodeService, tieredCache);
    }

    private static GeoIpClient.IpGeoResult geo(String postal) {
        return new GeoIpClient.IpGeoResult("8.8.8.8", 37.4056, -122.0775, "US", "United States",
                "California", "Mountain View", postal, "America/Los_Angeles", "Google LLC",
                "ipinfo", "IP geolocation by ipinfo.io");
    }

    private static ReverseGeocodeVO rev(String postcode, List<String> postcodes) {
        ReverseGeocodeVO vo = new ReverseGeocodeVO();
        vo.setId(32000001L);
        vo.setClazz("local");
        vo.setLicence("local-db");
        vo.setDisplayName("Mountain View / Santa Clara County / California / United States");
        vo.setAddresstype("CITY");
        Map<String, String> addr = new LinkedHashMap<>();
        addr.put("country", "United States");
        addr.put("country_code", "us");
        addr.put("state", "California");
        addr.put("city", "Mountain View");
        vo.setAddress(addr);
        vo.setPostcode(postcode);
        vo.setPostcodes(postcodes == null ? List.of() : postcodes);
        return vo;
    }

    @Test
    void locateByIp_mergesProviderPostalAndReversePostcodes() {
        when(geoIpClient.lookup("8.8.8.8")).thenReturn(geo("94043"));
        when(geoGeocodeService.reverse(37.4056, -122.0775, "zh", "US"))
                .thenReturn(rev("94043", List.of("94043", "94041", "94042")));

        IpLocationVO vo = service.locateByIp("8.8.8.8", "zh");

        assertEquals("8.8.8.8", vo.getIp());
        assertEquals(37.4056, vo.getLatitude(), 1e-6);
        assertEquals(-122.0775, vo.getLongitude(), 1e-6);
        assertEquals("US", vo.getCountryCode());
        assertEquals("Mountain View", vo.getCity());
        assertEquals("94043", vo.getPostalCode());
        assertEquals("94043", vo.getAddress().get("postcode"));
        assertTrue(vo.getPostcodes().containsAll(List.of("94043", "94041", "94042")));
        assertEquals("94043", vo.getPostcodes().get(0));
        assertEquals(32000001L, vo.getRegionId());
        assertEquals("local", vo.getReverseSource());
        assertEquals("ipinfo", vo.getSource());
        assertTrue(vo.getDisplayName().contains("Mountain View"));
    }

    @Test
    void locateByIp_providerWithoutPostalFallsBackToReversePostcode() {
        when(geoIpClient.lookup("8.8.8.8")).thenReturn(geo(null));
        when(geoGeocodeService.reverse(37.4056, -122.0775, null, "US"))
                .thenReturn(rev("11120", List.of("11120", "11121")));

        IpLocationVO vo = service.locateByIp("8.8.8.8", null);

        assertEquals("11120", vo.getPostalCode());
        assertEquals("11120", vo.getAddress().get("postcode"));
        assertEquals(List.of("11120", "11121"), vo.getPostcodes());
    }

    @Test
    void locateByIp_reverseFailureStillReturnsProviderWithPostal() {
        when(geoIpClient.lookup("8.8.8.8")).thenReturn(geo("94043"));
        when(geoGeocodeService.reverse(any(Double.class), any(Double.class), any(), anyString()))
                .thenThrow(new RuntimeException("reverse down"));

        IpLocationVO vo = service.locateByIp("8.8.8.8", "en");

        assertEquals("94043", vo.getPostalCode());
        assertEquals("94043", vo.getAddress().get("postcode"));
        assertEquals("ip-only", vo.getReverseSource());
        assertEquals("Mountain View, California, United States", vo.getDisplayName());
        assertFalse(vo.getPostcodes().isEmpty());
    }

    @Test
    void locateByIp_coarseReverseUsesProviderDisplayAndKeepsOnlyPrimaryPostal() {
        ReverseGeocodeVO coarse = new ReverseGeocodeVO();
        coarse.setId(20006487L);
        coarse.setClazz("nominatim");
        coarse.setDisplayName("美国/Virginia");
        coarse.setAddresstype("STATE");
        Map<String, String> addr = new LinkedHashMap<>();
        addr.put("country", "美国");
        addr.put("state", "Virginia");
        coarse.setAddress(addr);
        coarse.setPostcode("20149");
        coarse.setPostcodes(List.of("20147", "20148", "20149"));
        when(geoGeocodeService.reverse(39.03, -77.5, "zh", "US")).thenReturn(coarse);

        GeoIpClient.IpGeoResult geoResult = new GeoIpClient.IpGeoResult("8.8.8.8", 39.03, -77.5, "US",
                "United States", "Virginia", "Ashburn", "20149", "America/New_York", "Google LLC",
                "ip-api", "IP geolocation by ip-api.com");
        when(geoIpClient.lookup("8.8.8.8")).thenReturn(geoResult);

        IpLocationVO vo = service.locateByIp("8.8.8.8", "zh");

        assertEquals("Ashburn, Virginia, United States", vo.getDisplayName());
        assertEquals("20149", vo.getPostalCode());
        assertEquals(List.of("20149"), vo.getPostcodes());
        assertEquals("Ashburn", vo.getAddress().get("city"));
        assertEquals("20149", vo.getAddress().get("postcode"));
    }

    @Test
    void locateByIp_invalidIpRejectedBeforeCacheOrClient() {
        BizException ex = assertThrows(BizException.class, () -> service.locateByIp("127.0.0.1", "zh"));
        assertEquals(ErrorCode.IP_INVALID.getCode(), ex.getCode());
        verify(geoIpClient, times(0)).lookup(anyString());
    }

    @Test
    void locateByIp_secondCallUsesCache() {
        when(geoIpClient.lookup("8.8.8.8")).thenReturn(geo("94043"));
        when(geoGeocodeService.reverse(37.4056, -122.0775, "zh", "US"))
                .thenReturn(rev("94043", List.of("94043")));

        service.locateByIp("8.8.8.8", "zh");
        long deadline = System.currentTimeMillis() + 2000L;
        while (tieredCache.localEstimatedSize() == 0 && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(5L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        IpLocationVO second = service.locateByIp("8.8.8.8", "zh");

        assertEquals("94043", second.getPostalCode());
        verify(geoIpClient, times(1)).lookup("8.8.8.8");
        verify(geoGeocodeService, times(1)).reverse(37.4056, -122.0775, "zh", "US");
    }
}
