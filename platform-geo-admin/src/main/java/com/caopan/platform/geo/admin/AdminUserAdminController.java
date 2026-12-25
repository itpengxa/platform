package com.caopan.platform.geo.admin;

import com.caopan.platform.common.api.PageResult;
import com.caopan.platform.common.api.Result;
import com.caopan.platform.geo.admin.AdminOperationLogService.RecordRequest;
import com.caopan.platform.geo.admin.access.AdminUserAdminService;
import com.caopan.platform.geo.admin.access.AdminUserAdminService.AdminUserVO;
import com.caopan.platform.geo.admin.access.AdminUserAdminService.CreateRequest;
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
 * 管理员用户维护 API。
 */
@Tag(name = "管理端-管理员账号", description = "管理员账号：分页、创建、重置密码、启停")
@RestController
@RequestMapping("/admin/platform/v1/admins")
public class AdminUserAdminController {

    private final AdminUserAdminService adminUserAdminService;
    private final AdminOperationLogService operationLogService;
    private final AdminOperatorResolver operatorResolver;

    public AdminUserAdminController(
            AdminUserAdminService adminUserAdminService,
            AdminOperationLogService operationLogService,
            AdminOperatorResolver operatorResolver) {
        this.adminUserAdminService = adminUserAdminService;
        this.operationLogService = operationLogService;
        this.operatorResolver = operatorResolver;
    }

    @Operation(summary = "分页查询管理员账号",
            description = "按用户名前缀、账号状态分页查询管理员账号。pageNum 小于 1 时按 1 处理；pageSize 限制在 1–100。"
                    + "返回 total、pageNum、pageSize 及 AdminUserVO 列表（含 id、username、displayName、status、createdAt、updatedAt，不返回密码哈希）。"
                    + "需管理端鉴权，未鉴权返回 HTTP 401（业务码 40101）。")
    @GetMapping("/page")
    public Result<PageResult<AdminUserVO>> page(
            @Parameter(description = "用户名前缀，模糊匹配（LIKE '前缀%'），可空", example = "admin")
            @RequestParam(required = false) String username,
            @Parameter(description = "账号状态过滤：1=启用，0=停用，可空", example = "1")
            @RequestParam(required = false) Integer status,
            @Parameter(description = "页码，从 1 开始；小于 1 按 1 处理", example = "1", required = false)
            @RequestParam(defaultValue = "1") int pageNum,
            @Parameter(description = "每页条数，默认 20；范围 1–100，超出自动收敛", example = "20", required = false)
            @RequestParam(defaultValue = "20") int pageSize) {
        return Result.ok(adminUserAdminService.page(username, status, pageNum, pageSize));
    }

    @Operation(summary = "创建管理员账号",
            description = "创建启用的管理员账号（status=1）。username 必填，需匹配 ^[A-Za-z0-9_\\-]{2,64}$ 且不可重复；password 必填且不少于 5 位；"
                    + "displayName 可空，缺省取 username。返回新建的 AdminUserVO 并记录操作日志。"
                    + "参数非法（含用户名格式错误、重复、密码过短）返回业务码 40000；未鉴权返回 HTTP 401（业务码 40101）。")
    @PostMapping
    public Result<AdminUserVO> create(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "创建管理员请求体。字段：username（必填，2–64 位字母/数字/下划线/连字符，示例 operator01）；password（必填，至少 5 位，示例 Passw0rd!）；"
                            + "displayName（可空，显示名称，缺省取 username，示例 运营管理员）。"
                            + "示例 JSON：{\"username\":\"operator01\",\"password\":\"Passw0rd!\",\"displayName\":\"运营管理员\"}",
                    required = true)
            @RequestBody CreateRequest req, HttpServletRequest request) {
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        try {
            AdminUserVO vo = adminUserAdminService.create(req);
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.ok(
                    "admin", "CREATE", "platform_admin_user",
                    vo == null || vo.id() == null ? null : String.valueOf(vo.id()),
                    "username=" + (req == null ? null : req.username()),
                    null,
                    vo == null ? null : ("id=" + vo.id() + ", username=" + vo.username()
                            + ", status=" + vo.status()),
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            return Result.ok(vo);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.fail(
                    "admin", "CREATE", "platform_admin_user", null,
                    "username=" + (req == null ? null : req.username()),
                    e.getMessage(), op.operator(), op.operatorId(), op.clientIp(), cost));
            throw e;
        }
    }

    @Operation(summary = "重置管理员密码",
            description = "按管理员 ID 重置密码：新密码必填且不少于 5 位；重置成功后吊销该管理员所有活跃会话（需重新登录）。"
                    + "返回 data=null 的成功结果并记录操作日志（密码值不落日志）。账号不存在或密码为空/不足 5 位返回业务码 40000；未鉴权返回 HTTP 401（业务码 40101）。")
    @PutMapping("/{id}/password")
    public Result<Void> resetPassword(
            @Parameter(description = "管理员用户 ID", example = "1001", required = true)
            @PathVariable Long id,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "重置密码请求体。字段：password（必填，新密码明文，至少 5 位）。"
                            + "示例 JSON：{\"password\":\"NewPassw0rd!\"}",
                    required = true)
            @RequestBody Map<String, String> body,
            HttpServletRequest request) {
        String pwd = body == null ? null : body.get("password");
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        try {
            adminUserAdminService.resetPassword(id, pwd);
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.ok(
                    "admin", "RESET_PASSWORD", "platform_admin_user", String.valueOf(id),
                    "reset password (value redacted)",
                    null, null,
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            return Result.ok(null);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.fail(
                    "admin", "RESET_PASSWORD", "platform_admin_user", String.valueOf(id),
                    "reset password", e.getMessage(),
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            throw e;
        }
    }

    @Operation(summary = "启用或停用管理员账号",
            description = "按管理员 ID 启停账号：status=1 启用、status=0 停用（停用会吊销该账号所有活跃会话），其他值返回业务码 40000。"
                    + "状态取值优先取查询参数 status，其次取请求体 status 字段；两者都未提供时按 0（停用）处理。"
                    + "返回 data=null 的成功结果并记录操作日志。账号不存在返回业务码 40000；未鉴权返回 HTTP 401（业务码 40101）。")
    @PatchMapping("/{id}/status")
    public Result<Void> patchStatus(
            @Parameter(description = "管理员用户 ID", example = "1001", required = true)
            @PathVariable Long id,
            @Parameter(description = "目标状态：1=启用，0=停用；可空，缺省时回退读取请求体 status，仍缺省则按 0 处理", example = "0")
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
        int target = resolved == null ? 0 : resolved;
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        try {
            adminUserAdminService.patchStatus(id, target);
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.ok(
                    "admin", "STATUS", "platform_admin_user", String.valueOf(id),
                    "status -> " + target,
                    null, "status=" + target,
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            return Result.ok(null);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.fail(
                    "admin", "STATUS", "platform_admin_user", String.valueOf(id),
                    "status -> " + target, e.getMessage(),
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            throw e;
        }
    }
}
