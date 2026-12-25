package com.caopan.platform.geo.admin.access;

import com.caopan.platform.common.api.PageResult;
import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.geo.entity.PlatformAccessClient;
import com.caopan.platform.geo.mapper.PlatformAccessClientMapper;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 接入方白名单管理（GEO-002）。
 */
@Service
public class AccessClientAdminService {

    private static final Pattern CLIENT_CODE = Pattern.compile("^[A-Za-z0-9_\\-]{2,64}$");

    private final PlatformAccessClientMapper clientMapper;

    public AccessClientAdminService(PlatformAccessClientMapper clientMapper) {
        this.clientMapper = clientMapper;
    }

    public PageResult<AccessClientVO> page(String clientCode, Integer status, Integer allowIssue,
                                           int pageNum, int pageSize) {
        int pn = Math.max(pageNum, 1);
        int ps = Math.min(Math.max(pageSize, 1), 100);
        String codeFilter = StringUtils.hasText(clientCode) ? clientCode.trim() : null;
        long total = clientMapper.countAdmin(codeFilter, status, allowIssue);
        List<PlatformAccessClient> rows = clientMapper.pageAdmin(codeFilter, status, allowIssue,
                (pn - 1) * ps, ps);
        List<AccessClientVO> list = rows.stream().map(this::toVo).toList();
        return PageResult.of(total, pn, ps, list);
    }

    @Transactional
    public AccessClientVO create(AccessClientCreateRequest req) {
        String code = normalizeCode(req.clientCode());
        if (clientMapper.findByCode(code) != null) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        LocalDateTime now = LocalDateTime.now();
        PlatformAccessClient row = new PlatformAccessClient();
        row.setClientCode(code);
        row.setClientName(trimRequired(req.clientName(), "clientName"));
        row.setStatus(1);
        row.setAllowIssue(req.allowIssue() == null ? 1 : req.allowIssue());
        row.setRemark(trimOptional(req.remark()));
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        clientMapper.insert(row);
        return toVo(row);
    }

    @Transactional
    public void update(Long id, AccessClientUpdateRequest req) {
        PlatformAccessClient row = requireClient(id);
        if (StringUtils.hasText(req.clientName())) {
            row.setClientName(req.clientName().trim());
        }
        if (req.allowIssue() != null) {
            row.setAllowIssue(req.allowIssue());
        }
        row.setRemark(trimOptional(req.remark()));
        row.setUpdatedAt(LocalDateTime.now());
        clientMapper.updateById(row);
    }

    @Transactional
    public void patchStatus(Long id, int status) {
        if (status != 0 && status != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        PlatformAccessClient row = requireClient(id);
        row.setStatus(status);
        row.setUpdatedAt(LocalDateTime.now());
        clientMapper.updateById(row);
    }

    private PlatformAccessClient requireClient(Long id) {
        PlatformAccessClient row = clientMapper.selectById(id);
        if (row == null) {
            throw new BizException(ErrorCode.CLIENT_NOT_FOUND);
        }
        return row;
    }

    private static String normalizeCode(String clientCode) {
        if (!StringUtils.hasText(clientCode)) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        String code = clientCode.trim();
        if (!CLIENT_CODE.matcher(code).matches()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return code;
    }

    private static String trimRequired(String s, String field) {
        if (!StringUtils.hasText(s)) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return s.trim();
    }

    private static String trimOptional(String s) {
        return StringUtils.hasText(s) ? s.trim() : null;
    }

    private AccessClientVO toVo(PlatformAccessClient c) {
        return new AccessClientVO(
                c.getId(), c.getClientCode(), c.getClientName(),
                c.getStatus(), c.getAllowIssue(), c.getRemark(),
                c.getCreatedAt(), c.getUpdatedAt());
    }

    @Schema(description = "接入方白名单信息（管理端分页列表与新建返回元素）")
    public record AccessClientVO(
            @Schema(description = "接入方主键 ID", example = "2")
            Long id,
            @Schema(description = "接入方编码（唯一，2–64 位字母/数字/下划线/短横线，创建后不可修改）", example = "crm")
            String clientCode,
            @Schema(description = "接入方展示名称", example = "CRM 系统")
            String clientName,
            @Schema(description = "状态：1 启用，0 停用（停用后其下 Token 鉴权失败）", example = "1")
            Integer status,
            @Schema(description = "是否允许签发 Token：1 允许，0 禁止", example = "1")
            Integer allowIssue,
            @Schema(description = "用途说明（备注，可空）", example = "客户关系管理系统调用")
            String remark,
            @Schema(description = "创建时间", example = "2026-01-15T10:30:00")
            java.time.LocalDateTime createdAt,
            @Schema(description = "更新时间", example = "2026-01-16T09:15:00")
            java.time.LocalDateTime updatedAt) {
    }

    @Schema(description = "新建接入方请求")
    public record AccessClientCreateRequest(
            @Schema(description = "接入方编码（必填，唯一，2–64 位字母/数字/下划线/短横线，创建后不可修改）", example = "crm", requiredMode = Schema.RequiredMode.REQUIRED)
            String clientCode,
            @Schema(description = "接入方展示名称（必填）", example = "CRM 系统", requiredMode = Schema.RequiredMode.REQUIRED)
            String clientName,
            @Schema(description = "是否允许签发 Token（可选，默认 1）：1 允许，0 禁止", example = "1")
            Integer allowIssue,
            @Schema(description = "用途说明（可选）", example = "客户关系管理系统调用")
            String remark) {
    }

    @Schema(description = "更新接入方请求（按字段增量更新，未传或为 null 的字段保持不变）")
    public record AccessClientUpdateRequest(
            @Schema(description = "接入方展示名称（可选；传非空值才更新，空白值忽略）", example = "CRM 系统")
            String clientName,
            @Schema(description = "是否允许签发 Token（可选；传 null 不修改）：1 允许，0 禁止", example = "1")
            Integer allowIssue,
            @Schema(description = "用途说明（可选；非空时更新，传 null 或空字符串保持原值不变）", example = "客户关系管理系统调用")
            String remark) {
    }
}
