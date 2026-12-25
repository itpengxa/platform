package com.caopan.platform.geo.admin;

import com.caopan.platform.common.api.PageResult;
import com.caopan.platform.common.api.Result;
import com.caopan.platform.geo.admin.AdminOperationLogService.RecordRequest;
import com.caopan.platform.geo.admin.access.AccessClientAdminService;
import com.caopan.platform.geo.admin.access.AccessClientAdminService.AccessClientCreateRequest;
import com.caopan.platform.geo.admin.access.AccessClientAdminService.AccessClientUpdateRequest;
import com.caopan.platform.geo.admin.access.AccessClientAdminService.AccessClientVO;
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
 * 接入方白名单管理 API（GEO-002）。
 */
@Tag(name = "管理端-接入客户端", description = "接入方白名单：分页、创建、修改、启停")
@RestController
@RequestMapping("/admin/platform/v1/clients")
public class AccessClientAdminController {

    private final AccessClientAdminService service;
    private final AdminOperationLogService operationLogService;
    private final AdminOperatorResolver operatorResolver;

    public AccessClientAdminController(
            AccessClientAdminService service,
            AdminOperationLogService operationLogService,
            AdminOperatorResolver operatorResolver) {
        this.service = service;
        this.operationLogService = operationLogService;
        this.operatorResolver = operatorResolver;
    }

    @Operation(summary = "分页查询接入客户端",
            description = "按接入方编码前缀、状态、是否允许签发 Token 分页查询接入方白名单。"
                    + "pageNum 小于 1 时按 1 处理；pageSize 限制在 1–100，超出自动收敛。"
                    + "返回 total、pageNum、pageSize 及 AccessClientVO 列表（含 id、clientCode、clientName、status、allowIssue、remark、createdAt、updatedAt）。"
                    + "需管理端鉴权，未鉴权返回 HTTP 401（业务码 40101）。")
    @GetMapping("/page")
    public Result<PageResult<AccessClientVO>> page(
            @Parameter(description = "接入方编码前缀，模糊匹配（LIKE '前缀%'），可空", example = "partner-a")
            @RequestParam(required = false) String clientCode,
            @Parameter(description = "状态过滤：1=启用，0=停用，可空", example = "1")
            @RequestParam(required = false) Integer status,
            @Parameter(description = "是否允许签发 Token：1=允许，0=不允许，可空", example = "1")
            @RequestParam(required = false) Integer allowIssue,
            @Parameter(description = "页码，从 1 开始；小于 1 按 1 处理", example = "1", required = false)
            @RequestParam(defaultValue = "1") int pageNum,
            @Parameter(description = "每页条数，默认 20；范围 1–100，超出自动收敛", example = "20", required = false)
            @RequestParam(defaultValue = "20") int pageSize) {
        return Result.ok(service.page(clientCode, status, allowIssue, pageNum, pageSize));
    }

    @Operation(summary = "创建接入客户端",
            description = "创建接入方白名单记录，新建记录默认启用（status=1）。clientCode 必填，需匹配 ^[A-Za-z0-9_\\-]{2,64}$ 且不可重复；"
                    + "clientName 必填非空；allowIssue 缺省为 1（1=允许签发 Token，0=不允许）；remark 可空。"
                    + "返回新建的 AccessClientVO 并记录管理端操作日志。参数非法或编码重复返回业务码 40000；未鉴权返回 HTTP 401（业务码 40101）。")
    @PostMapping
    public Result<AccessClientVO> create(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "创建接入客户端请求体。字段：clientCode（必填，2–64 位字母/数字/下划线/连字符，示例 partner-a）；clientName（必填，接入方名称）；"
                            + "allowIssue（可空，1=允许签发 Token，0=不允许，缺省 1）；remark（可空，备注）。"
                            + "示例 JSON：{\"clientCode\":\"partner-a\",\"clientName\":\"伙伴A\",\"allowIssue\":1,\"remark\":\"测试接入\"}",
                    required = true)
            @RequestBody AccessClientCreateRequest req, HttpServletRequest request) {
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        try {
            AccessClientVO vo = service.create(req);
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.ok(
                    "client", "CREATE", "platform_access_client",
                    vo == null || vo.id() == null ? null : String.valueOf(vo.id()),
                    "clientCode=" + (req == null ? null : req.clientCode())
                            + ", allowIssue=" + (req == null ? null : req.allowIssue()),
                    null,
                    vo == null ? null : ("id=" + vo.id() + ", clientCode=" + vo.clientCode()
                            + ", status=" + vo.status() + ", allowIssue=" + vo.allowIssue()),
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            return Result.ok(vo);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.fail(
                    "client", "CREATE", "platform_access_client", null,
                    "clientCode=" + (req == null ? null : req.clientCode()),
                    e.getMessage(), op.operator(), op.operatorId(), op.clientIp(), cost));
            throw e;
        }
    }

    @Operation(summary = "修改接入客户端",
            description = "按 ID 修改接入方白名单，仅更新传入字段：clientName 非空时更新名称，allowIssue 非 null 时更新，remark 传非空值时更新（传 null 或空白保持原值不变）。"
                    + "返回 data=null 的成功结果，并记录修改操作日志。ID 不存在返回业务码 40010（CLIENT_NOT_FOUND）；未鉴权返回 HTTP 401（业务码 40101）。")
    @PutMapping("/{id}")
    public Result<Void> update(
            @Parameter(description = "接入客户端 ID", example = "1001", required = true)
            @PathVariable Long id,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "修改接入客户端请求体（字段均可空，仅非空字段生效）。字段：clientName（接入方名称，非空时更新）；allowIssue（1=允许签发，0=不允许）；"
                            + "remark（备注，传非空值时更新，传 null 或空白保持原值不变）。"
                            + "示例 JSON：{\"clientName\":\"伙伴A-新\",\"allowIssue\":0,\"remark\":\"暂停签发\"}",
                    required = true)
            @RequestBody AccessClientUpdateRequest req,
            HttpServletRequest request) {
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        try {
            service.update(id, req);
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.ok(
                    "client", "UPDATE", "platform_access_client", String.valueOf(id),
                    "clientName=" + (req == null ? null : req.clientName())
                            + ", allowIssue=" + (req == null ? null : req.allowIssue()),
                    null, null,
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            return Result.ok(null);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.fail(
                    "client", "UPDATE", "platform_access_client", String.valueOf(id),
                    "update", e.getMessage(), op.operator(), op.operatorId(), op.clientIp(), cost));
            throw e;
        }
    }

    @Operation(summary = "启用或停用接入客户端",
            description = "按 ID 启停接入方白名单：status=1 启用、status=0 停用，其他值返回业务码 40000。"
                    + "请求体优先读取 status 字段，缺失时兼容读取 value 字段；两者都缺失时按 0（停用）处理。"
                    + "返回 data=null 的成功结果，并记录状态变更操作日志。ID 不存在返回业务码 40010（CLIENT_NOT_FOUND）；未鉴权返回 HTTP 401（业务码 40101）。")
    @PatchMapping("/{id}/status")
    public Result<Void> patchStatus(
            @Parameter(description = "接入客户端 ID", example = "1001", required = true)
            @PathVariable Long id,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "启停状态请求体。字段：status（必填，1=启用，0=停用；兼容字段 value 作为别名；均缺省时按 0 处理）。"
                            + "示例 JSON：{\"status\":0}",
                    required = true)
            @RequestBody Map<String, Integer> body,
            HttpServletRequest request) {
        Integer status = body == null ? null : body.get("status");
        if (status == null) {
            status = body == null ? null : body.get("value");
        }
        int resolved = status == null ? 0 : status;
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        try {
            service.patchStatus(id, resolved);
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.ok(
                    "client", "STATUS", "platform_access_client", String.valueOf(id),
                    "status -> " + resolved,
                    null, "status=" + resolved,
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            return Result.ok(null);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.fail(
                    "client", "STATUS", "platform_access_client", String.valueOf(id),
                    "status -> " + resolved, e.getMessage(),
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            throw e;
        }
    }
}
