package com.caopan.platform.geo.controller;

import com.caopan.platform.api.GeoApiPaths;
import com.caopan.platform.api.annotation.GeoApi;
import com.caopan.platform.api.service.GeoGeocodeService;
import com.caopan.platform.api.service.GeoIpService;
import com.caopan.platform.api.vo.IpLocationVO;
import com.caopan.platform.api.vo.ReverseGeocodeVO;
import com.caopan.platform.common.api.Result;
import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.util.StringUtils;

/**
 * 经纬度反查 / IP 定位详细地址（用户侧 Token 鉴权）。
 * <p>1) {@code GET /api/geo/v1/geocode/reverse}：经纬度 → 详细地址 + 邮编；
 * 优先本库 {@code geo_region} 坐标近邻，无覆盖时回退 Nominatim。
 * 2) {@code GET /api/geo/v1/geocode/ip}：IP → 经纬度 → 详细地址 + 邮编；
 * IP 定位供应商给出经纬度/城市/邮编，再复用本库反查补齐详细地址（GEO-004 高保功能）。</p>
 */
@GeoApi
@RestController
@RequestMapping(GeoApiPaths.GEO_V1)
public class GeoGeocodeController {

    private final GeoGeocodeService geoGeocodeService;
    private final GeoIpService geoIpService;

    public GeoGeocodeController(GeoGeocodeService geoGeocodeService, GeoIpService geoIpService) {
        this.geoGeocodeService = geoGeocodeService;
        this.geoIpService = geoIpService;
    }

    /**
     * 经纬度 → 详细地址。
     *
     * @param lat         纬度（必填）
     * @param lon         经度（与 lng 二选一）
     * @param lng         经度别名
     * @param lang        语言偏好 local/en/zh，可空
     * @param countryCode 可选 ISO2，缩小本库近邻范围
     */
    @GetMapping(GeoApiPaths.GEOCODE_REVERSE_SUFFIX)
    public Result<ReverseGeocodeVO> reverse(
            @RequestParam Double lat,
            @RequestParam(required = false) Double lon,
            @RequestParam(required = false) Double lng,
            @RequestParam(required = false) String lang,
            @RequestParam(required = false) String countryCode) {
        Double longitude = lon != null ? lon : lng;
        if (longitude == null) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return Result.ok(geoGeocodeService.reverse(lat, longitude, lang, countryCode));
    }

    /**
     * IP → 经纬度 → 详细地址（含邮编）。
     *
     * @param ip  公网 IPv4/IPv6 字面量；不传时取本机直连 remoteAddr（经网关部署时请显式传客户端 IP）
     * @param lang 语言偏好 local/en/zh，可空
     * @param request 请求（用于未传 ip 时取 remoteAddr）
     * @return IP 定位结果（latitude/longitude、displayName、address、postalCode/postcodes）
     */
    @GetMapping(GeoApiPaths.GEOCODE_IP_SUFFIX)
    public Result<IpLocationVO> locateByIp(
            @RequestParam(required = false) String ip,
            @RequestParam(required = false) String lang,
            HttpServletRequest request) {
        String target = StringUtils.hasText(ip)
                ? ip.trim()
                : (request == null ? null : request.getRemoteAddr());
        return Result.ok(geoIpService.locateByIp(target, lang));
    }
}
