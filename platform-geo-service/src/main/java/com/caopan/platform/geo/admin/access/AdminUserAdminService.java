package com.caopan.platform.geo.admin.access;

import com.caopan.platform.common.api.PageResult;
import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.geo.entity.PlatformAdminUser;
import com.caopan.platform.geo.mapper.PlatformAdminUserMapper;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理员用户维护（GEO-002）。
 */
@Service
public class AdminUserAdminService {

    private final PlatformAdminUserMapper userMapper;
    private final AdminAuthService adminAuthService;

    public AdminUserAdminService(PlatformAdminUserMapper userMapper, AdminAuthService adminAuthService) {
        this.userMapper = userMapper;
        this.adminAuthService = adminAuthService;
    }

    public PageResult<AdminUserVO> page(String username, Integer status, int pageNum, int pageSize) {
        int pn = Math.max(pageNum, 1);
        int ps = Math.min(Math.max(pageSize, 1), 100);
        String u = StringUtils.hasText(username) ? username.trim() : null;
        long total = userMapper.countAdmin(u, status);
        List<PlatformAdminUser> rows = userMapper.pageAdmin(u, status, (pn - 1) * ps, ps);
        return PageResult.of(total, pn, ps, rows.stream().map(this::toVo).toList());
    }

    public AdminUserVO create(CreateRequest req) {
        PlatformAdminUser user = adminAuthService.createUser(req.username(), req.password(), req.displayName());
        return toVo(user);
    }

    public void resetPassword(Long id, String newPassword) {
        adminAuthService.updatePassword(id, newPassword);
    }

    public void patchStatus(Long id, int status) {
        adminAuthService.patchStatus(id, status);
    }

    public void updateProfile(Long id, String displayName) {
        PlatformAdminUser user = userMapper.selectById(id);
        if (user == null) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        if (StringUtils.hasText(displayName)) {
            user.setDisplayName(displayName.trim());
        }
        user.setUpdatedAt(LocalDateTime.now());
        userMapper.updateById(user);
    }

    private AdminUserVO toVo(PlatformAdminUser u) {
        return new AdminUserVO(u.getId(), u.getUsername(), u.getDisplayName(), u.getStatus(),
                u.getCreatedAt(), u.getUpdatedAt());
    }

    @Schema(description = "管理员用户信息（管理端分页/新建返回元素）")
    public record AdminUserVO(
            @Schema(description = "管理员用户主键 ID", example = "1")
            Long id,
            @Schema(description = "登录用户名（唯一，2–64 位字母/数字/下划线/短横线）", example = "admin")
            String username,
            @Schema(description = "显示名称", example = "系统管理员")
            String displayName,
            @Schema(description = "状态：1 启用，0 停用（停用后已有会话立即失效）", example = "1")
            Integer status,
            @Schema(description = "创建时间", example = "2026-01-15T10:30:00")
            LocalDateTime createdAt,
            @Schema(description = "更新时间", example = "2026-01-16T09:15:00")
            LocalDateTime updatedAt) {
    }

    @Schema(description = "新建管理员用户请求")
    public record CreateRequest(
            @Schema(description = "登录用户名（必填；唯一，2–64 位字母/数字/下划线/短横线）", example = "ops_admin", requiredMode = Schema.RequiredMode.REQUIRED)
            String username,
            @Schema(description = "登录密码（必填；至少 5 位）", example = "P@ssw0rd123", requiredMode = Schema.RequiredMode.REQUIRED)
            String password,
            @Schema(description = "显示名称（可选；不传或空白时默认使用 username）", example = "运维管理员")
            String displayName) {
    }
}
