package com.caopan.platform.geo.controller;

import com.caopan.platform.api.GeoApiPaths;
import com.caopan.platform.api.annotation.GeoApi;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RequestMapping;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用户侧 GEO API 契约/切点边界测试（GEO-004）。
 */
class GeoApiContractTest {

    private static final List<Class<?>> USER_CONTROLLERS = List.of(
            GeoController.class, GeoGeocodeController.class,
            GeoPostalCodeController.class, GeoReportController.class);

    @Test
    void allUserControllersMarkedGeoApiAndMountedUnderV1() {
        for (Class<?> c : USER_CONTROLLERS) {
            assertNotNull(c.getAnnotation(GeoApi.class), c.getSimpleName() + " 缺少 @GeoApi");
            RequestMapping rm = c.getAnnotation(RequestMapping.class);
            assertNotNull(rm, c.getSimpleName() + " 缺少 @RequestMapping");
            assertEquals(1, rm.value().length);
            assertEquals(GeoApiPaths.GEO_V1, rm.value()[0]);
        }
    }

    @Test
    void pathConstantsAreAbsoluteAndBoundarySafe() {
        assertEquals("/api/geo/v1", GeoApiPaths.GEO_V1);
        assertEquals("/api/geo/v1/countries", GeoApiPaths.COUNTRIES);
        assertEquals("/api/geo/v1/regions/children", GeoApiPaths.REGIONS_CHILDREN);
        assertEquals("/api/geo/v1/regions/tree", GeoApiPaths.REGIONS_TREE);
        assertEquals("/api/geo/v1/regions/search", GeoApiPaths.REGIONS_SEARCH);
        assertEquals("/api/geo/v1/postal-codes", GeoApiPaths.POSTAL_CODES);
        assertEquals("/api/geo/v1/geocode/reverse", GeoApiPaths.GEOCODE_REVERSE);
        assertEquals("/api/geo/v1/geocode/ip", GeoApiPaths.GEOCODE_IP);
        assertEquals("/api/geo/v1/report/missing", GeoApiPaths.REPORT_MISSING);
        assertEquals("/api/platform/v1/auth/token/issue", GeoApiPaths.TOKEN_ISSUE);

        assertTrue(GeoApiPaths.isGeoApiUri("/api/geo/v1"));
        assertTrue(GeoApiPaths.isGeoApiUri("/api/geo/v1/countries"));
        assertTrue(!GeoApiPaths.isGeoApiUri("/api/geo/v1abc/countries"));
        assertTrue(!GeoApiPaths.isGeoApiUri("/api/geo/v11/countries"));
        assertTrue(!GeoApiPaths.isGeoApiUri("/admin/geo/v1/regions"));
        assertTrue(!GeoApiPaths.isGeoApiUri(null));
    }
}
