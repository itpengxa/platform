package com.caopan.platform.geo.controller;

import com.caopan.platform.api.GeoApiPaths;
import com.caopan.platform.api.annotation.GeoApi;
import com.caopan.platform.api.service.GeoReportService;
import com.caopan.platform.api.vo.ReportMissingRequest;
import com.caopan.platform.api.vo.ReportResponse;
import com.caopan.platform.common.api.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "缺省上报", description = "用户侧上报缺失/错误区划或邮编（写库并进入管理端审核；受 Token 鉴权与上报频率限制）")
public class GeoReportController {

    private final GeoReportService geoReportService;

    public GeoReportController(GeoReportService geoReportService) {
        this.geoReportService = geoReportService;
    }

    @PostMapping(GeoApiPaths.REPORT_MISSING_SUFFIX)
    @Operation(summary = "上报缺失/错误数据",
            description = "提交缺失区划、缺失邮编或错误数据反馈；请求体 ReportMissingRequest（字段说明见 Schema）。"
                    + "返回 ReportResponse（含上报记录 id、处理状态等）；记录写入平台上报统计并进入管理端审核列表。"
                    + "需用户侧 Token（test 可关）；必填字段缺失/格式错误返回 PARAM_INVALID；"
                    + "同一接入方超过每小时上报上限返回限流错误（rate-limit-per-token-per-hour）。")
    public Result<ReportResponse> reportMissing(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(description = "缺省/错误数据上报内容（字段含义见 ReportMissingRequest Schema）", required = true)
            @RequestBody ReportMissingRequest req) {
        return Result.ok(geoReportService.reportMissing(req));
    }
}
