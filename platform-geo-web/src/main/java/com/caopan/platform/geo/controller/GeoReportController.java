package com.caopan.platform.geo.controller;

import com.caopan.platform.api.GeoApiPaths;
import com.caopan.platform.api.annotation.GeoApi;
import com.caopan.platform.api.service.GeoReportService;
import com.caopan.platform.api.vo.ReportMissingRequest;
import com.caopan.platform.api.vo.ReportResponse;
import com.caopan.platform.common.api.Result;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户侧缺省上报 API（GEO-002，走 Token 切面）。
 */
@GeoApi
@RestController
@RequestMapping(GeoApiPaths.GEO_V1)
public class GeoReportController {

    private final GeoReportService geoReportService;

    public GeoReportController(GeoReportService geoReportService) {
        this.geoReportService = geoReportService;
    }

    @PostMapping(GeoApiPaths.REPORT_MISSING_SUFFIX)
    public Result<ReportResponse> reportMissing(@RequestBody ReportMissingRequest req) {
        return Result.ok(geoReportService.reportMissing(req));
    }
}
