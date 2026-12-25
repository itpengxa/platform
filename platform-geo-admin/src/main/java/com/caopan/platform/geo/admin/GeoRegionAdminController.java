package com.caopan.platform.geo.admin;

import com.caopan.platform.common.api.PageResult;
import com.caopan.platform.common.api.Result;
import com.caopan.platform.geo.admin.AdminOperationLogService.RecordRequest;
import com.caopan.platform.geo.admin.GeoAdminService.GeoRegionAdminVO;
import com.caopan.platform.geo.admin.GeoAdminService.GeoRegionCreateRequest;
import com.caopan.platform.geo.admin.GeoAdminService.GeoRegionUpdateRequest;
import com.caopan.platform.geo.admin.support.AdminOperatorResolver;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 区划主表管理 API（GEO-002）。
 */
@Tag(name = "管理端-区划管理", description = "行政区划 L1–L4 管理：分页、详情、创建、修改、启停")
@RestController
@RequestMapping("/admin/geo/v1/regions")
public class GeoRegionAdminController {

    private final GeoAdminService geoAdminService;
    private final AdminOperationLogService operationLogService;
    private final AdminOperatorResolver operatorResolver;

    public GeoRegionAdminController(
            GeoAdminService geoAdminService,
            AdminOperationLogService operationLogService,
            AdminOperatorResolver operatorResolver) {
        this.geoAdminService = geoAdminService;
        this.operationLogService = operationLogService;
        this.operatorResolver = operatorResolver;
    }

    @Operation(summary = "分页查询区划列表",
            description = "按国家、父节点、层级、关键词、状态、来源分页查询行政区划主表（L1–L4）。pageNum 小于 1 时按 1 处理；pageSize 限制在 1–100。"
                    + "countryCode 去空格并转大写后精确匹配；keyword 模糊匹配 name/nameEn/nameCh/code，但禁止包含 % 或 _（否则返回业务码 40000）；"
                    + "source 去空格后精确匹配。无任何筛选条件且 offset 超过 20000 时会自动收敛页码（返回的 pageNum 可能小于请求值）以保护深分页。"
                    + "返回 PageResult<GeoRegionAdminVO>。需管理端鉴权，未鉴权返回 HTTP 401（业务码 40101）。")
    @GetMapping("/page")
    public Result<PageResult<GeoRegionAdminVO>> page(
            @Parameter(description = "国家 ISO2 码，去空格转大写后精确匹配，可空", example = "CN")
            @RequestParam(required = false) String countryCode,
            @Parameter(description = "父区划 ID，精确匹配，可空", example = "1001")
            @RequestParam(required = false) Long parentId,
            @Parameter(description = "行政层级过滤：1=国家，2=省，3=市，4=区县，可空", example = "2")
            @RequestParam(required = false) Integer level,
            @Parameter(description = "关键词，模糊匹配 name/nameEn/nameCh/code；禁止包含 % 或 _，可空", example = "杭州")
            @RequestParam(required = false) String keyword,
            @Parameter(description = "状态过滤：1=启用，0=停用，可空", example = "1")
            @RequestParam(required = false) Integer status,
            @Parameter(description = "数据来源，去空格后精确匹配（如 admin、user_report 或导入数据集标识），可空", example = "admin")
            @RequestParam(required = false) String source,
            @Parameter(description = "页码，从 1 开始；小于 1 按 1 处理", example = "1", required = false)
            @RequestParam(defaultValue = "1") int pageNum,
            @Parameter(description = "每页条数，默认 20；范围 1–100，超出自动收敛", example = "20", required = false)
            @RequestParam(defaultValue = "20") int pageSize) {
        return Result.ok(geoAdminService.page(countryCode, parentId, level, keyword, status, source, pageNum, pageSize));
    }

    @Operation(summary = "查询区划详情",
            description = "按区划 ID 查询主表详情（不限状态），返回 GeoRegionAdminVO（含父 ID、国家码、name/nameEn/nameCh、code、level、path、isLeaf、经纬度、status、sort、source、"
                    + "createdAt、updatedAt 及 fullPathName 完整路径名）。区划不存在返回业务码 40003（REGION_NOT_FOUND）；未鉴权返回 HTTP 401（业务码 40101）。")
    @GetMapping("/{id}")
    public Result<GeoRegionAdminVO> detail(
            @Parameter(description = "区划 ID", example = "1001", required = true)
            @PathVariable Long id) {
        return Result.ok(geoAdminService.detail(id));
    }

    @Operation(summary = "创建区划",
            description = "在指定父区划下创建 L2–L4 区划（主表不含 L5，L5 请走 /regions-l5）。parentId 必填且须为已启用的 L1–L3 父节点，否则返回业务码 40013（PARENT_INVALID）；"
                    + "name 必填非空；同父节点下 name 或 nameEn 重复返回业务码 40012（REGION_DUPLICATE）。新层级自动取 parent.level+1，countryCode 继承父节点，source 固定 admin，"
                    + "status 缺省 1，sort 缺省 0，并将父节点 isLeaf 置 0、失效相关缓存。返回新建的 GeoRegionAdminVO。缺参/参数非法返回业务码 40000；未鉴权返回 HTTP 401（业务码 40101）。")
    @PostMapping
    public Result<GeoRegionAdminVO> create(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "创建区划请求体。字段：parentId（必填，已启用的 L1–L3 父区划 ID，示例 1001）；name（必填，区划名称）；nameEn（可空，英文名）；nameCh（可空，中文名）；"
                            + "code（可空，区划编码）；latitude（可空，纬度）；longitude（可空，经度）；sort（可空，排序值，缺省 0）；status（可空，1=启用/0=停用，缺省 1）。"
                            + "示例 JSON：{\"parentId\":1001,\"name\":\"西湖区\",\"nameEn\":\"Xihu\",\"nameCh\":\"西湖区\",\"code\":\"330106\",\"latitude\":30.259,\"longitude\":120.130,\"sort\":1,\"status\":1}",
                    required = true)
            @RequestBody GeoRegionCreateRequest req,
            HttpServletRequest request) {
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        try {
            GeoRegionAdminVO vo = geoAdminService.create(req);
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.ok(
                    "region", "CREATE", "geo_region",
                    vo == null || vo.id() == null ? null : String.valueOf(vo.id()),
                    "parentId=" + (req == null ? null : req.parentId())
                            + ", name=" + (req == null ? null : req.name())
                            + ", status=" + (req == null ? null : req.status()),
                    null,
                    vo == null ? null : ("id=" + vo.id() + ", name=" + vo.name()
                            + ", parentId=" + vo.parentId() + ", status=" + vo.status()),
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            return Result.ok(vo);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.fail(
                    "region", "CREATE", "geo_region", null,
                    "parentId=" + (req == null ? null : req.parentId()) + ", name=" + (req == null ? null : req.name()),
                    e.getMessage(), op.operator(), op.operatorId(), op.clientIp(), cost));
            throw e;
        }
    }

    @Operation(summary = "修改区划",
            description = "按区划 ID 修改主表信息，仅更新传入字段：name 非空时校验同父同名并更新；nameEn/nameCh/code 传非空值时更新（空白按不修改处理）；latitude/longitude/sort/status 非 null 时更新；不支持修改父节点与层级。"
                    + "修改成功后失效相关缓存并记录修改前后快照。区划不存在返回业务码 40003（REGION_NOT_FOUND）；同父下 name 或 nameEn 重复返回业务码 40012（REGION_DUPLICATE）；未鉴权返回 HTTP 401（业务码 40101）。")
    @PutMapping("/{id}")
    public Result<Void> update(
            @Parameter(description = "区划 ID", example = "1001", required = true)
            @PathVariable Long id,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "修改区划请求体（字段均可空，未传或 null 保持不变）。字段：name（区划名称，非空时校验重名）；nameEn（英文名，非空时更新）；nameCh（中文名，非空时更新）；"
                            + "code（区划编码，非空时更新）；latitude（纬度）；longitude（经度）；sort（排序值）；status（1=启用/0=停用）。"
                            + "示例 JSON：{\"name\":\"西湖区\",\"nameEn\":\"Xihu\",\"sort\":2,\"status\":1}",
                    required = true)
            @RequestBody GeoRegionUpdateRequest req,
            HttpServletRequest request) {
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        GeoRegionAdminVO before = null;
        try {
            before = geoAdminService.detail(id);
        } catch (Exception ignored) {
            // detail miss will fail again in update
        }
        try {
            geoAdminService.update(id, req);
            GeoRegionAdminVO after = geoAdminService.detail(id);
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.ok(
                    "region", "UPDATE", "geo_region", String.valueOf(id),
                    "name=" + (req == null ? null : req.name())
                            + ", status=" + (req == null ? null : req.status()),
                    snapshot(before), snapshot(after),
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            return Result.ok(null);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.fail(
                    "region", "UPDATE", "geo_region", String.valueOf(id),
                    "update", e.getMessage(), op.operator(), op.operatorId(), op.clientIp(), cost));
            throw e;
        }
    }

    @Operation(summary = "启用或停用区划",
            description = "按区划 ID 启停主表区划：status=1 启用、status=0 停用，其他值返回业务码 40000。"
                    + "状态优先取查询参数 status，其次取请求体 status 字段；都未提供时按 0（停用）处理。成功后失效相关缓存并记录状态变更日志。"
                    + "区划不存在返回业务码 40003（REGION_NOT_FOUND）；未鉴权返回 HTTP 401（业务码 40101）。")
    @PatchMapping("/{id}/status")
    public Result<Void> patchStatus(
            @Parameter(description = "区划 ID", example = "1001", required = true)
            @PathVariable Long id,
            @Parameter(description = "目标状态：1=启用，0=停用；可空，缺省时回退读取请求体 status，仍缺省则按 0 处理", example = "1")
            @RequestParam(required = false) Integer status,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "启停状态请求体（可空）。字段：status（1=启用，0=停用；仅在查询参数 status 缺失时生效）。"
                            + "示例 JSON：{\"status\":0}",
                    required = false)
            @RequestBody(required = false) Map<String, Integer> body,
            HttpServletRequest request) {
        Integer resolved = status;
        if (resolved == null && body != null) {
            resolved = body.get("status");
        }
        if (resolved == null) {
            resolved = 0;
        }
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        Integer oldStatus = null;
        try {
            GeoRegionAdminVO before = geoAdminService.detail(id);
            oldStatus = before == null ? null : before.status();
        } catch (Exception ignored) {
            // ignore
        }
        try {
            geoAdminService.patchStatus(id, resolved);
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.ok(
                    "region", "STATUS", "geo_region", String.valueOf(id),
                    "status " + oldStatus + " -> " + resolved,
                    oldStatus == null ? null : ("status=" + oldStatus),
                    "status=" + resolved,
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            return Result.ok(null);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.fail(
                    "region", "STATUS", "geo_region", String.valueOf(id),
                    "status -> " + resolved, e.getMessage(),
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            throw e;
        }
    }

    private static String snapshot(GeoRegionAdminVO vo) {
        if (vo == null) {
            return null;
        }
        return "id=" + vo.id()
                + ", name=" + vo.name()
                + ", parentId=" + vo.parentId()
                + ", status=" + vo.status()
                + ", countryCode=" + vo.countryCode();
    }
}
