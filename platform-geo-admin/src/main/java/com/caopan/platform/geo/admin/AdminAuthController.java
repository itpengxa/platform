package com.caopan.platform.geo.admin;

import com.caopan.platform.common.api.Result;
import com.caopan.platform.geo.access.AdminSessionCaller;
import com.caopan.platform.geo.admin.access.AdminAuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 管理端登录（GEO-002）。登录接口放行，其余需会话 Token。
 */
@Tag(name = "管理端-认证", description = "管理员登录、登出、当前登录信息")
@RestController
@RequestMapping("/admin/platform/v1/auth")
public class AdminAuthController {

    public static final String HEADER_ADMIN_TOKEN = "X-Admin-Token";

    private final AdminAuthService adminAuthService;

    public AdminAuthController(AdminAuthService adminAuthService) {
        this.adminAuthService = adminAuthService;
    }

    @Operation(summary = "管理员登录",
            description = "使用管理员账号密码登录；校验通过后吊销该账号原有活跃会话并创建新会话，返回 token、username、displayName 与 expireAt"
                    + "（ISO-8601 本地时间字符串，会话有效期由运行配置 platform.geo.admin.session-ttl-days 决定）。"
                    + "后续管理端请求通过请求头 X-Admin-Token 或 Authorization: Bearer <token> 携带令牌；登录接口免鉴权。"
                    + "用户名或密码为空返回业务码 40000；账号不存在、已停用或密码错误返回 HTTP 401（业务码 40101）。")
    @PostMapping("/login")
    public Result<Map<String, Object>> login(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "管理员登录请求体。字段：username（必填，管理员用户名，示例 admin）；password（必填，密码明文）。"
                            + "示例 JSON：{\"username\":\"admin\",\"password\":\"Admin@123\"}",
                    required = true)
            @RequestBody LoginRequest req) {
        AdminAuthService.LoginResult r = adminAuthService.login(
                req == null ? null : req.username(),
                req == null ? null : req.password());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", r.token());
        data.put("username", r.username());
        data.put("displayName", r.displayName());
        data.put("expireAt", r.expireAt() == null ? null : r.expireAt().toString());
        return Result.ok(data);
    }

    @Operation(summary = "管理员登出",
            description = "吊销当前请求携带的管理员会话令牌（支持请求头 X-Admin-Token 或 Authorization: Bearer）。"
                    + "服务层对空令牌直接返回，接口幂等；返回 data=null 的成功结果。"
                    + "管理端接口需鉴权，未鉴权（缺少有效会话且未提供兼容 X-Admin-Secret）返回 HTTP 401（业务码 40101）。")
    @PostMapping("/logout")
    public Result<Void> logout(HttpServletRequest request) {
        adminAuthService.logout(extractToken(request));
        return Result.ok(null);
    }

    @Operation(summary = "获取当前登录管理员",
            description = "根据请求头 X-Admin-Token 或 Authorization: Bearer 解析当前管理员会话，返回 userId、username、displayName。"
                    + "未携带令牌、会话不存在或已过期返回 HTTP 401（业务码 40101）。")
    @GetMapping("/me")
    public Result<Map<String, Object>> me(HttpServletRequest request) {
        AdminSessionCaller caller = adminAuthService.requireSession(extractToken(request));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("userId", caller.userId());
        data.put("username", caller.username());
        data.put("displayName", caller.displayName());
        return Result.ok(data);
    }

    public static String extractToken(HttpServletRequest request) {
        String header = request.getHeader(HEADER_ADMIN_TOKEN);
        if (StringUtils.hasText(header)) {
            return header.trim();
        }
        String auth = request.getHeader("Authorization");
        if (StringUtils.hasText(auth) && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return auth.substring(7).trim();
        }
        return null;
    }

    @Schema(description = "管理员登录请求体")
    public record LoginRequest(
            @Schema(description = "管理员用户名，必填", example = "admin",
                    requiredMode = Schema.RequiredMode.REQUIRED)
            String username,
            @Schema(description = "登录密码明文，必填", example = "Admin@123",
                    requiredMode = Schema.RequiredMode.REQUIRED)
            String password) {
    }
}
