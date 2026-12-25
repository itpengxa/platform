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
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "地理编码与反查", description = "经纬度反查详细地址（优先本库坐标、Nominatim 兜底）与 IP 定位到详细地址+邮编（GEO-004 高保）")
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
    @Operation(summary = "经纬度反查详细地址",
            description = "经纬度 → 行政区划路径 + 邮编（postcode/postcodes/address.postcode）。"
                    + "优先本库 geo_region 坐标近邻（reverseSource=local）；无覆盖时回退 Nominatim，"
                    + "并按原始地址向上匹配 L2/L3/L4（跨阶段择优、同省/州优先、整词兜底）。"
                    + "lat 必填，lon 与 lng 二选一；lang=local/en/zh；countryCode 可选（ISO2，用于缩小近邻与同省优先范围，"
                    + "传错/缺失国别可能导致跨省误匹配，建议与坐标同国传入）。缺少经度或坐标越界返回 PARAM_INVALID。")
    public Result<ReverseGeocodeVO> reverse(
            @Parameter(description = "纬度（WGS84，-90~90，必填）", example = "48.8566")
            @RequestParam Double lat,
            @Parameter(description = "经度（WGS84，-180~180；与 lng 二选一）", example = "2.3522")
            @RequestParam(required = false) Double lon,
            @Parameter(description = "经度别名（兼容 lng；与 lon 二选一）", example = "2.3522")
            @RequestParam(required = false) Double lng,
            @Parameter(description = "语言偏好：local/en/zh（缺省 local）", example = "zh")
            @RequestParam(required = false) String lang,
            @Parameter(description = "国家 ISO2 过滤（可选，建议传；如 FR、CN、US）", example = "FR")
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
    @Operation(summary = "IP 定位到详细地址",
            description = "IP → 经纬度 → 详细地址 + 邮编（GEO-004 高保）。ip 不传时取请求 remoteAddr（经网关部署请显式传客户端 IP）；"
                    + "仅接受公网 IPv4/IPv6，内网/保留/非法地址返回 PARAM_INVALID。IP 定位供应商（ip-api，失败回退 ipinfo）"
                    + "给出经纬度/城市/邮编，再复用本库反查或 Nominatim 补齐详细地址；返回 latitude/longitude、countryCode、"
                    + "displayName、address、postalCode/postcodes（必带邮编）、source、reverseSource。"
                    + "供应商均不可用返回 IP_LOCATE_FAILED；同一 IP+lang 结果缓存（platform:geo:ip:*），受 IP 限流约束。")
    public Result<IpLocationVO> locateByIp(
            @Parameter(description = "公网 IPv4/IPv6 字面量（可空；为空时取 remoteAddr）", example = "8.8.8.8")
            @RequestParam(required = false) String ip,
            @Parameter(description = "语言偏好：local/en/zh（缺省 local）", example = "zh")
            @RequestParam(required = false) String lang,
            HttpServletRequest request) {
        String target = StringUtils.hasText(ip)
                ? ip.trim()
                : (request == null ? null : request.getRemoteAddr());
        return Result.ok(geoIpService.locateByIp(target, lang));
    }
}
