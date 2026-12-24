package com.caopan.platform.api.service;

import com.caopan.platform.api.vo.IpLocationVO;

/**
 * IP 定位与详细地址反查契约（GEO-004 高保功能）。
 * <p>链路：IP → IP 定位供应商给出经纬度（及国家/省/市/邮编）→ 复用本库经纬度反查得到详细地址 →
 * 合并邮编（IP 供应商 ZIP 优先，本库 {@code geo_postal_code} 反查补充），保证返回带邮编。</p>
 * <p>入口：{@code GET /api/geo/v1/geocode/ip}；实现：{@code IpLocationService}。</p>
 */
public interface GeoIpService {

    /**
     * 通过 IP 查询经纬度与详细地址（含邮编）。
     *
     * @param ip   公网 IPv4/IPv6 字面量（必填；私网/回环/保留地址拒绝）
     * @param lang 语言偏好 local/en/zh，可空
     * @return IP 定位结果（经纬度、详细地址、邮编列表）
     */
    IpLocationVO locateByIp(String ip, String lang);
}
