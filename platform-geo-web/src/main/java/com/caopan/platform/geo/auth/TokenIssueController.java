package com.caopan.platform.geo.auth;

import com.caopan.platform.common.api.Result;
import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.geo.access.AccessTokenService;
import com.caopan.platform.geo.config.runtime.EffectiveAuthSettings;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Token 签发控制器（GEO-001 / platform-geo-web）。
 * <p>HTTP 接入层放在 web 模块；当配置了 {@code platform.geo.auth.issue-secret} 时，
 * 必须携带 Header {@code X-Platform-Issue-Secret}。</p>
 */
@RestController
@RequestMapping("/api/platform/v1/auth/token")
@Tag(name = "令牌签发", description = "无 Token 鉴权签发用户侧长效访问令牌（需签发密钥 X-Platform-Issue-Secret；明文 token 仅返回一次）")
public class TokenIssueController {

    public static final String HEADER_ISSUE_SECRET = "X-Platform-Issue-Secret";

    private final AccessTokenService accessTokenService;
    private final EffectiveAuthSettings authSettings;

    public TokenIssueController(AccessTokenService accessTokenService, EffectiveAuthSettings authSettings) {
        this.accessTokenService = accessTokenService;
        this.authSettings = authSettings;
    }

    /**
     * 为接入方签发长效 Token（明文仅返回一次）。
     */
    @PostMapping("/issue")
    @Operation(summary = "签发访问令牌",
            description = "为接入方签发长效访问令牌（默认有效期 365 天，可配置）。请求体可选，字段 clientCode/clientName；"
                    + "当配置了 platform.geo.auth.issue-secret 时，必须携带请求头 X-Platform-Issue-Secret，否则返回 401。"
                    + "同一客户 60 秒内重复签发受签发锁限制（issue-lock-seconds），避免并发重复发令牌。"
                    + "返回 data 字段：clientCode（接入方编码）、token（明文令牌，仅本次返回，请立即保存）、tokenPrefix（前缀，用于展示/定位）。")
    public Result<Map<String, String>> issue(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(description = "签发请求体（可空）：clientCode 接入方编码、clientName 接入方名称", required = false)
            @RequestBody(required = false) TokenIssueRequest request,
            HttpServletRequest http) {
        assertIssueSecret(http);
        String code = request == null ? null : request.clientCode();
        String name = request == null ? null : request.clientName();
        AccessTokenService.IssuedToken issued = accessTokenService.issue(code, name);
        Map<String, String> data = new LinkedHashMap<>();
        data.put("clientCode", issued.clientCode());
        data.put("token", issued.token());
        data.put("tokenPrefix", issued.tokenPrefix());
        return Result.ok(data);
    }

    private void assertIssueSecret(HttpServletRequest http) {
        String expected = authSettings.normalizedIssueSecret();
        if (!StringUtils.hasText(expected)) {
            return;
        }
        if (!expected.equals(http.getHeader(HEADER_ISSUE_SECRET))) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
    }

    /** 签发请求体（Jackson 可直接反序列化为 record）。 */
    @Schema(description = "令牌签发请求体（可空；不传时按服务端默认接入方/匿名规则处理）")
    public record TokenIssueRequest(
            @Schema(description = "接入方编码（clientCode），需已在管理端白名单登记并允许签发", example = "partner-a")
            String clientCode,
            @Schema(description = "接入方名称（展示用；未登记时用于建单/记录）", example = "合作方 A")
            String clientName) {
    }
}
