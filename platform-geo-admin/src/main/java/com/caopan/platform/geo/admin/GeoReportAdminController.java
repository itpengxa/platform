package com.caopan.platform.geo.admin;

import com.caopan.platform.common.api.PageResult;
import com.caopan.platform.common.api.Result;
import com.caopan.platform.geo.admin.AdminOperationLogService.RecordRequest;
import com.caopan.platform.geo.admin.support.AdminOperatorResolver;
import com.caopan.platform.geo.entity.GeoRegionReport;
import com.caopan.platform.geo.report.GeoReportServiceImpl;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

/**
 * 上报记录管理 API（GEO-002）。
 */
@Tag(name = "管理端-缺省上报审核", description = "缺省/错误数据上报：分页查询、通过、驳回")
@RestController
@RequestMapping("/admin/geo/v1/reports")
public class GeoReportAdminController {

    private final GeoReportServiceImpl geoReportService;
    private final AdminOperationLogService operationLogService;
    private final AdminOperatorResolver operatorResolver;

    public GeoReportAdminController(
            GeoReportServiceImpl geoReportService,
            AdminOperationLogService operationLogService,
            AdminOperatorResolver operatorResolver) {
        this.geoReportService = geoReportService;
        this.operationLogService = operationLogService;
        this.operatorResolver = operatorResolver;
    }

    @Operation(summary = "分页查询上报记录",
            description = "按审核结果状态、国家码、接入方编码前缀、创建时间范围分页查询缺省/错误数据上报记录，按 id 倒序。pageNum 小于 1 时按 1 处理；pageSize 限制在 1–100。"
                    + "resultStatus 精确匹配（AUTO_CREATED、GEOCODE_FAIL、DISTANCE_REJECT、ALREADY_EXISTS、PARENT_NO_COORD、MANUAL_CREATED、REJECTED）；"
                    + "countryCode 精确匹配；clientCode 前缀匹配（LIKE '前缀%'）；from/to 为闭区间，格式为 ISO-8601 日期时间（yyyy-MM-dd'T'HH:mm:ss）。"
                    + "返回 PageResult<GeoRegionReport>（含上报缺失名称、地理编码经纬度、距离、结果状态、regionId、时间等）。需管理端鉴权，未鉴权返回 HTTP 401（业务码 40101）。")
    @GetMapping("/page")
    public Result<PageResult<GeoRegionReport>> page(
            @Parameter(description = "审核结果状态，精确匹配：AUTO_CREATED/GEOCODE_FAIL/DISTANCE_REJECT/ALREADY_EXISTS/PARENT_NO_COORD/MANUAL_CREATED/REJECTED，可空",
                    example = "DISTANCE_REJECT")
            @RequestParam(required = false) String resultStatus,
            @Parameter(description = "国家 ISO2 码，精确匹配，可空", example = "CN")
            @RequestParam(required = false) String countryCode,
            @Parameter(description = "接入方编码前缀，模糊匹配（LIKE '前缀%'），可空", example = "partner-a")
            @RequestParam(required = false) String clientCode,
            @Parameter(description = "创建时间起（含），ISO-8601 日期时间格式 yyyy-MM-dd'T'HH:mm:ss，可空", example = "2026-12-01T00:00:00")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @Parameter(description = "创建时间止（含），ISO-8601 日期时间格式 yyyy-MM-dd'T'HH:mm:ss，可空", example = "2026-12-31T23:59:59")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @Parameter(description = "页码，从 1 开始；小于 1 按 1 处理", example = "1", required = false)
            @RequestParam(defaultValue = "1") int pageNum,
            @Parameter(description = "每页条数，默认 20；范围 1–100，超出自动收敛", example = "20", required = false)
            @RequestParam(defaultValue = "20") int pageSize) {
        return Result.ok(geoReportService.pageAdmin(resultStatus, countryCode, clientCode,
                from, to, pageNum, pageSize));
    }

    @Operation(summary = "通过上报并创建区划",
            description = "审核通过指定上报记录。仅 DISTANCE_REJECT 或 PARENT_NO_COORD 状态可审核；已为 AUTO_CREATED 或 MANUAL_CREATED 时幂等返回成功；其余状态返回业务码 40000。"
                    + "通过时校验上报父节点仍启用（否则业务码 40013 PARENT_INVALID），按上报缺失名称与地理编码经纬度在父节点下自动创建区划（父为 L4 时写入 L5 表，父层级 >4 返回业务码 40013），"
                    + "并将上报状态置为 MANUAL_CREATED、回填 regionId。返回 data=null 的成功结果（不返回新建区划 ID）并记录操作日志。"
                    + "上报记录不存在、状态不允许或并发更新失败返回业务码 40000；未鉴权返回 HTTP 401（业务码 40101）。")
    @PostMapping("/{id}/approve")
    public Result<Void> approve(
            @Parameter(description = "上报记录 ID", example = "1001", required = true)
            @PathVariable Long id, HttpServletRequest request) {
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        try {
            geoReportService.approve(id);
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.ok(
                    "report", "APPROVE", "geo_region_report", String.valueOf(id),
                    "approve report id=" + id,
                    null, "resultStatus=MANUAL_CREATED",
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            return Result.ok(null);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.fail(
                    "report", "APPROVE", "geo_region_report", String.valueOf(id),
                    "approve", e.getMessage(),
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            throw e;
        }
    }

    @Operation(summary = "驳回上报记录",
            description = "审核驳回指定上报记录。仅 DISTANCE_REJECT 或 PARENT_NO_COORD 状态可驳回，其他状态（含已通过、已驳回等）返回业务码 40000；"
                    + "驳回后将 resultStatus 置为 REJECTED，不创建区划。返回 data=null 的成功结果并记录操作日志。"
                    + "上报记录不存在、状态不允许或并发更新失败返回业务码 40000；未鉴权返回 HTTP 401（业务码 40101）。")
    @PostMapping("/{id}/reject")
    public Result<Void> reject(
            @Parameter(description = "上报记录 ID", example = "1001", required = true)
            @PathVariable Long id, HttpServletRequest request) {
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        try {
            geoReportService.reject(id);
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.ok(
                    "report", "REJECT", "geo_region_report", String.valueOf(id),
                    "reject report id=" + id,
                    null, "resultStatus=REJECTED",
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            return Result.ok(null);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.fail(
                    "report", "REJECT", "geo_region_report", String.valueOf(id),
                    "reject", e.getMessage(),
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            throw e;
        }
    }
}
