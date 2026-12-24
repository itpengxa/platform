package com.caopan.platform.geo.controller;

import com.caopan.platform.api.vo.IpLocationVO;
import com.caopan.platform.api.vo.ReverseGeocodeVO;
import com.caopan.platform.common.api.Result;
import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.api.service.GeoGeocodeService;
import com.caopan.platform.api.service.GeoIpService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import jakarta.servlet.http.HttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GeoGeocodeControllerTest {

    @Mock
    private GeoGeocodeService geoGeocodeService;

    @Mock
    private GeoIpService geoIpService;

    @InjectMocks
    private GeoGeocodeController controller;

    @Test
    void reverse_usesLon() {
        ReverseGeocodeVO vo = new ReverseGeocodeVO();
        vo.setDisplayName("x");
        when(geoGeocodeService.reverse(20.78, 105.35, "zh", null)).thenReturn(vo);

        Result<ReverseGeocodeVO> result = controller.reverse(20.78, 105.35, null, "zh", null);
        assertEquals(0, result.getCode());
        assertEquals("x", result.getData().getDisplayName());
        verify(geoGeocodeService).reverse(20.78, 105.35, "zh", null);
    }

    @Test
    void reverse_fallsBackToLng() {
        ReverseGeocodeVO vo = new ReverseGeocodeVO();
        when(geoGeocodeService.reverse(1.0, 2.0, null, "VN")).thenReturn(vo);

        Result<ReverseGeocodeVO> result = controller.reverse(1.0, null, 2.0, null, "VN");
        assertEquals(0, result.getCode());
        verify(geoGeocodeService).reverse(1.0, 2.0, null, "VN");
    }

    @Test
    void reverse_missingLon_throws() {
        BizException ex = assertThrows(BizException.class,
                () -> controller.reverse(1.0, null, null, null, null));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), ex.getCode());
    }

    @Test
    void locateByIp_passesExplicitIpAndLang() {
        IpLocationVO vo = new IpLocationVO();
        vo.setIp("8.8.8.8");
        vo.setPostalCode("94043");
        when(geoIpService.locateByIp("8.8.8.8", "zh")).thenReturn(vo);

        Result<IpLocationVO> result = controller.locateByIp(" 8.8.8.8 ", "zh", null);
        assertEquals(0, result.getCode());
        assertEquals("94043", result.getData().getPostalCode());
        verify(geoIpService).locateByIp("8.8.8.8", "zh");
    }

    @Test
    void locateByIp_blankUsesRemoteAddr() {
        HttpServletRequest request = org.mockito.Mockito.mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn("1.1.1.1");
        IpLocationVO vo = new IpLocationVO();
        when(geoIpService.locateByIp("1.1.1.1", null)).thenReturn(vo);

        Result<IpLocationVO> result = controller.locateByIp(null, null, request);
        assertEquals(0, result.getCode());
        verify(geoIpService).locateByIp("1.1.1.1", null);
    }
}
