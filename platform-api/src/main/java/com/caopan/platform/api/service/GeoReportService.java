package com.caopan.platform.api.service;

import com.caopan.platform.api.vo.ReportMissingRequest;
import com.caopan.platform.api.vo.ReportResponse;

/**
 * 用户侧缺省区划上报契约（GEO-002 / GEO-004 契约收口）。
 * <p>实现位于 {@code platform-geo-service}（{@code GeoReportServiceImpl}）；Controller 仅依赖本接口。</p>
 */
public interface GeoReportService {

    /**
     * 上报缺失区划；根据父节点归属与距离策略决定是否自动创建（受运行时配置控制）。
     *
     * @param req 上报请求
     * @return 上报结果
     */
    ReportResponse reportMissing(ReportMissingRequest req);
}
