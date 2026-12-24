package com.caopan.platform.geo.controller;

import com.caopan.platform.api.service.GeoService;
import com.caopan.platform.api.vo.PostalCodeVO;
import com.caopan.platform.common.api.Result;
import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 邮编 Controller 纯单测（Mockito，不启容器）。
 */
@ExtendWith(MockitoExtension.class)
class GeoPostalCodeControllerTest {

    @Mock
    private GeoService geoService;

    @InjectMocks
    private GeoPostalCodeController controller;

    @Test
    void lookup_byCity_delegates() {
        PostalCodeVO vo = new PostalCodeVO();
        vo.setCountryCode("VN");
        vo.setPostalCode("11120");
        vo.setCityName("Phường Ba Đình");
        when(geoService.lookupPostalCodes("VN", "Hà Nội", null, 20)).thenReturn(List.of(vo));

        Result<List<PostalCodeVO>> result = controller.lookup("VN", "Hà Nội", null, 20);

        assertEquals(0, result.getCode());
        assertEquals(1, result.getData().size());
        assertEquals("11120", result.getData().get(0).getPostalCode());
        verify(geoService).lookupPostalCodes("VN", "Hà Nội", null, 20);
    }

    @Test
    void lookup_byRegion_delegates() {
        when(geoService.lookupPostalCodes("VN", null, 30000000L, 5)).thenReturn(List.of());

        Result<List<PostalCodeVO>> result = controller.lookup("VN", null, 30000000L, 5);

        assertEquals(0, result.getCode());
        assertEquals(0, result.getData().size());
        verify(geoService).lookupPostalCodes("VN", null, 30000000L, 5);
    }

    @Test
    void lookup_missingCountryOrCityAndRegion_throws() {
        BizException noCountry = assertThrows(BizException.class,
                () -> controller.lookup(" ", "Hà Nội", null, 20));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), noCountry.getCode());

        BizException noTarget = assertThrows(BizException.class,
                () -> controller.lookup("VN", "  ", null, 20));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), noTarget.getCode());

        BizException badRegion = assertThrows(BizException.class,
                () -> controller.lookup("VN", null, 0L, 20));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), badRegion.getCode());

        verifyNoInteractions(geoService);
    }
}
