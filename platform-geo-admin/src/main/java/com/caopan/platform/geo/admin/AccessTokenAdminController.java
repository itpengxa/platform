package com.caopan.platform.geo.admin;

import com.caopan.platform.common.api.PageResult;
import com.caopan.platform.common.api.Result;
import com.caopan.platform.geo.admin.AdminOperationLogService.RecordRequest;
import com.caopan.platform.geo.admin.access.AccessTokenAdminService;
import com.caopan.platform.geo.admin.access.AccessTokenAdminService.AccessTokenVO;
import com.caopan.platform.geo.admin.support.AdminOperatorResolver;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Token 管理 API（GEO-002）。
 */
@Tag(name = "管理端-访问令牌", description = "访问令牌：分页查询、签发、撤销")
@RestController
@RequestMapping("/admin/platform/v1/tokens")
public class AccessTokenAdminController {

    private final AccessTokenAdminService service;
    private final AdminOperationLogService operationLogService;
    private final AdminOperatorResolver operatorResolver;

    public AccessTokenAdminController(
            AccessTokenAdminService service,
            AdminOperationLogService operationLogService,
            AdminOperatorResolver operatorResolver) {
        this.service = service;
        this.operationLogService = operationLogService;
        this.operatorResolver = operatorResolver;
    }

    @Operation(summary = "分页查询访问令牌",
            description = "按接入方编码前缀、令牌状态分页查询已签发令牌。pageNum 小于 1 时按 1 处理；pageSize 限制在 1–100。"
                    + "返回 total、pageNum、pageSize 及 AccessTokenVO 列表（含 id、clientCode、tokenPrefix、status、createdAt，不返回令牌明文）。"
                    + "需管理端鉴权，未鉴权返回 HTTP 401（业务码 40101）。")
    @GetMapping("/page")
    public Result<PageResult<AccessTokenVO>> page(
            @Parameter(description = "接入方编码前缀，模糊匹配（LIKE '前缀%'），可空", example = "partner-a")
            @RequestParam(required = false) String clientCode,
            @Parameter(description = "令牌状态过滤：1=有效，0=已撤销，可空", example = "1")
            @RequestParam(required = false) Integer status,
            @Parameter(description = "页码，从 1 开始；小于 1 按 1 处理", example = "1", required = false)
            @RequestParam(defaultValue = "1") int pageNum,
            @Parameter(description = "每页条数，默认 20；范围 1–100，超出自动收敛", example = "20", required = false)
            @RequestParam(defaultValue = "20") int pageSize) {
        return Result.ok(service.page(clientCode, status, pageNum, pageSize));
    }

    @Operation(summary = "签发访问令牌",
            description = "为已入白名单的接入方签发（或轮换）长效 Token：先撤销该接入方原有有效令牌，再生成新令牌，明文 token 仅在本次响应中返回一次。"
                    + "clientCode 必填，需匹配 ^[A-Za-z0-9_\\-]{2,64}$ 且接入方已存在、启用（status=1）并允许签发（allowIssue=1）；"
                    + "clientName 可空，非空且与白名单名称不一致时同步更新接入方名称。返回 clientCode、token、tokenPrefix。"
                    + "接入方不存在返回业务码 40010（CLIENT_NOT_FOUND）；停用或不允许签发返回业务码 40011（CLIENT_NOT_ALLOWED）；参数非法返回业务码 40000；"
                    + "签发分布式锁获取失败返回业务码 50000；未鉴权返回 HTTP 401（业务码 40101）。")
    @PostMapping("/issue")
    public Result<Map<String, String>> issue(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "令牌签发请求体。字段：clientCode（必填，接入方编码，须已在白名单且启用并允许签发，示例 partner-a）；"
                            + "clientName（可空，传入且与当前名称不同时更新接入方名称，示例 伙伴A）。"
                            + "示例 JSON：{\"clientCode\":\"partner-a\",\"clientName\":\"伙伴A\"}",
                    required = true)
            @RequestBody Map<String, String> body, HttpServletRequest request) {
        String clientCode = body == null ? null : body.get("clientCode");
        String clientName = body == null ? null : body.get("clientName");
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        try {
            Map<String, String> issued = service.issue(clientCode, clientName);
            int cost = (int) (System.currentTimeMillis() - start);
            String prefix = issued == null ? null : issued.get("tokenPrefix");
            operationLogService.record(RecordRequest.ok(
                    "token", "ISSUE", "platform_access_token",
                    issued == null ? null : issued.get("clientCode"),
                    "clientCode=" + clientCode + ", tokenPrefix=" + prefix,
                    null,
                    "clientCode=" + (issued == null ? null : issued.get("clientCode"))
                            + ", tokenPrefix=" + prefix,
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            return Result.ok(issued);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.fail(
                    "token", "ISSUE", "platform_access_token", clientCode,
                    "clientCode=" + clientCode, e.getMessage(),
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            throw e;
        }
    }

    @Operation(summary = "撤销访问令牌",
            description = "按令牌 ID 撤销访问令牌（status 置为 0），仅对当前有效（status=1）的令牌生效。"
                    + "返回 data=null 的成功结果并记录操作日志。令牌不存在或已撤销（更新行数为 0）返回业务码 40000；未鉴权返回 HTTP 401（业务码 40101）。")
    @PostMapping("/{id}/revoke")
    public Result<Void> revoke(
            @Parameter(description = "访问令牌 ID", example = "1001", required = true)
            @PathVariable Long id, HttpServletRequest request) {
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        try {
            service.revoke(id);
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.ok(
                    "token", "REVOKE", "platform_access_token", String.valueOf(id),
                    "revoke token id=" + id,
                    null, "status=0",
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            return Result.ok(null);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.fail(
                    "token", "REVOKE", "platform_access_token", String.valueOf(id),
                    "revoke", e.getMessage(),
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            throw e;
        }
    }
}
