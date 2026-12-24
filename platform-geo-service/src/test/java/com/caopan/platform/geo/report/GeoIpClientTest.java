package com.caopan.platform.geo.report;

import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.geo.config.GeoIpProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GeoIpClientTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final GeoIpClient client = new GeoIpClient(
            new GeoIpProperties(false, "ip-api", "http://ip-api.com/json/", 3000, "", "ua", false), mapper);

    @Test
    void normalizeAndValidateIp_acceptsPublicLiteralsOnly() {
        assertEquals("8.8.8.8", GeoIpClient.normalizeAndValidateIp(" 8.8.8.8 "));
        assertEquals("1.1.1.1", GeoIpClient.normalizeAndValidateIp("1.1.1.1"));
        assertEquals("2001:4860:4860:0:0:0:0:8888", GeoIpClient.normalizeAndValidateIp("[2001:4860:4860::8888]"));
        for (String bad : new String[]{
                null, "", "example.com", "127.0.0.1", "10.0.0.1", "172.16.0.1", "192.168.1.1",
                "169.254.1.1", "0.0.0.0", "224.0.0.1", "100.64.0.1", "::1", "fe80::1", "fc00::1",
                "::ffff:8.8.8.8", "999.1.1.1", "8.8.8.8/24", "8.8.8.8:80", "8.8.8", "1.2.3.4.5"}) {
            BizException ex = assertThrows(BizException.class,
                    () -> GeoIpClient.normalizeAndValidateIp(bad), "should reject: " + bad);
            assertEquals(ErrorCode.IP_INVALID.getCode(), ex.getCode(), "code for: " + bad);
        }
    }

    @Test
    void parseIpInfo_mapsLocPostalAndMetadata() throws Exception {
        String json = "{\"ip\":\"8.8.8.8\",\"city\":\"Mountain View\",\"region\":\"California\","
                + "\"country\":\"US\",\"loc\":\"37.4056,-122.0775\",\"postal\":\"94043\","
                + "\"timezone\":\"America/Los_Angeles\",\"org\":\"AS15169 Google LLC\"}";
        GeoIpClient.IpGeoResult r = client.parseIpInfo(mapper.readTree(json), "8.8.8.8");
        assertEquals("8.8.8.8", r.ip());
        assertEquals(37.4056, r.lat(), 1e-6);
        assertEquals(-122.0775, r.lon(), 1e-6);
        assertEquals("US", r.countryCode());
        assertEquals("Mountain View", r.city());
        assertEquals("California", r.region());
        assertEquals("94043", r.postalCode());
        assertEquals("America/Los_Angeles", r.timezone());
        assertEquals("AS15169 Google LLC", r.isp());
        assertEquals("ipinfo", r.source());
        assertNull(r.country());
    }

    @Test
    void parseIpInfo_bogonOrMissingLocRejected() throws Exception {
        BizException bogon = assertThrows(BizException.class,
                () -> client.parseIpInfo(mapper.readTree("{\"ip\":\"10.0.0.1\",\"bogon\":true}"), "10.0.0.1"));
        assertEquals(ErrorCode.IP_INVALID.getCode(), bogon.getCode());
        BizException noLoc = assertThrows(BizException.class,
                () -> client.parseIpInfo(mapper.readTree("{\"ip\":\"8.8.8.8\",\"city\":\"x\"}"), "8.8.8.8"));
        assertEquals(ErrorCode.IP_LOCATE_FAILED.getCode(), noLoc.getCode());
    }

    @Test
    void parseIpApi_successAndFailedStatus() throws Exception {
        String json = "{\"status\":\"success\",\"country\":\"United States\",\"countryCode\":\"US\","
                + "\"regionName\":\"Virginia\",\"city\":\"Ashburn\",\"zip\":\"20149\","
                + "\"lat\":39.03,\"lon\":-77.5,\"timezone\":\"America/New_York\","
                + "\"isp\":\"Google LLC\",\"query\":\"8.8.8.8\"}";
        GeoIpClient.IpGeoResult r = client.parseIpApi(mapper.readTree(json), "8.8.8.8", "ip-api");
        assertEquals(39.03, r.lat(), 1e-6);
        assertEquals(-77.5, r.lon(), 1e-6);
        assertEquals("US", r.countryCode());
        assertEquals("United States", r.country());
        assertEquals("Virginia", r.region());
        assertEquals("Ashburn", r.city());
        assertEquals("20149", r.postalCode());
        assertEquals("ip-api", r.source());

        BizException failed = assertThrows(BizException.class,
                () -> client.parseIpApi(mapper.readTree("{\"status\":\"fail\",\"message\":\"reserved range\"}"),
                        "10.0.0.1", "ip-api"));
        assertEquals(ErrorCode.IP_LOCATE_FAILED.getCode(), failed.getCode());
    }
}
