package com.caopan.platform.api.service;

import com.caopan.platform.api.vo.ReverseGeocodeVO;

/**
 * 用户侧经纬度反查契约（GEO-002 / GEO-004 契约收口）。
 * <p>实现位于 {@code platform-geo-service}（{@code ReverseGeocodeService}）；Controller 仅依赖本接口。</p>
 */
public interface GeoGeocodeService {

    /**
     * 经纬度反查地址。
     *
     * @param lat         纬度（-90~90）
     * @param lon         经度（-180~180）
     * @param lang        语言偏好 local/en/zh，可空
     * @param countryCode 可选 ISO2，用于缩小本库近邻范围
     * @return Nominatim 风格精简地址结果
     */
    ReverseGeocodeVO reverse(Double lat, Double lon, String lang, String countryCode);
}
