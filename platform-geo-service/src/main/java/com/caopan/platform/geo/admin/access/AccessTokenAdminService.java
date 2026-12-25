package com.caopan.platform.geo.admin.access;

import com.caopan.platform.common.api.PageResult;
import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.geo.access.AccessTokenService;
import com.caopan.platform.geo.mapper.PlatformAccessTokenMapper;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

/**
 * Token 管理端服务（GEO-002）。
 */
@Service
public class AccessTokenAdminService {

    private final PlatformAccessTokenMapper tokenMapper;
    private final AccessTokenService accessTokenService;

    public AccessTokenAdminService(
            PlatformAccessTokenMapper tokenMapper,
            AccessTokenService accessTokenService) {
        this.tokenMapper = tokenMapper;
        this.accessTokenService = accessTokenService;
    }

    public PageResult<AccessTokenVO> page(String clientCode, Integer status, int pageNum, int pageSize) {
        int pn = Math.max(pageNum, 1);
        int ps = Math.min(Math.max(pageSize, 1), 100);
        String code = clientCode == null ? null : clientCode.trim();
        long total = tokenMapper.countAdmin(code, status);
        List<TokenAdminRow> rows = tokenMapper.pageAdmin(code, status, (pn - 1) * ps, ps);
        List<AccessTokenVO> list = rows.stream()
                .map(r -> new AccessTokenVO(r.id(), r.clientCode(), r.tokenPrefix(), r.status(), r.createdAt()))
                .toList();
        return PageResult.of(total, pn, ps, list);
    }

    public Map<String, String> issue(String clientCode, String clientName) {
        AccessTokenService.IssuedToken issued = accessTokenService.issue(clientCode, clientName);
        return Map.of(
                "clientCode", issued.clientCode(),
                "token", issued.token(),
                "tokenPrefix", issued.tokenPrefix());
    }

    @Transactional
    public void revoke(Long id) {
        int n = tokenMapper.revokeById(id);
        if (n == 0) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
    }

    /** Mapper 分页行。 */
    @Schema(description = "令牌分页查询 Mapper 内部行（转换为 AccessTokenVO 返回）")
    public record TokenAdminRow(
            @Schema(description = "令牌主键 ID", example = "12")
            Long id,
            @Schema(description = "所属接入方编码（关联 platform_access_client.client_code）", example = "crm")
            String clientCode,
            @Schema(description = "令牌明文前 8 位（仅用于排障/列表展示，不能单独用于鉴权）", example = "kQ3xYz9a")
            String tokenPrefix,
            @Schema(description = "令牌状态：1 有效，0 已吊销", example = "1")
            Integer status,
            @Schema(description = "令牌创建时间", example = "2026-01-15T10:30:00")
            java.time.LocalDateTime createdAt) {
    }

    @Schema(description = "访问令牌信息（管理端分页元素；不返回令牌明文与哈希）")
    public record AccessTokenVO(
            @Schema(description = "令牌主键 ID", example = "12")
            Long id,
            @Schema(description = "所属接入方编码（关联 platform_access_client.client_code）", example = "crm")
            String clientCode,
            @Schema(description = "令牌明文前 8 位（仅用于排障/列表展示，不能单独用于鉴权）", example = "kQ3xYz9a")
            String tokenPrefix,
            @Schema(description = "令牌状态：1 有效，0 已吊销", example = "1")
            Integer status,
            @Schema(description = "令牌创建时间", example = "2026-01-15T10:30:00")
            java.time.LocalDateTime createdAt) {
    }
}
