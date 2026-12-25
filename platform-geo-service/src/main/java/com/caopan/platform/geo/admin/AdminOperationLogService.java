package com.caopan.platform.geo.admin;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.caopan.platform.common.api.PageResult;
import com.caopan.platform.geo.entity.PlatformAdminOperationLog;
import com.caopan.platform.geo.mapper.PlatformAdminOperationLogMapper;
import io.swagger.v3.oas.annotations.media.Schema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * 管理端统一操作审计（写失败不阻断主流程）。
 */
@Service
public class AdminOperationLogService {

    private static final Logger log = LoggerFactory.getLogger(AdminOperationLogService.class);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int SUMMARY_MAX = 2000;
    private static final int SNAPSHOT_MAX = 8000;

    private final PlatformAdminOperationLogMapper mapper;

    public AdminOperationLogService(PlatformAdminOperationLogMapper mapper) {
        this.mapper = mapper;
    }

    public void record(RecordRequest req) {
        if (req == null || !StringUtils.hasText(req.module()) || !StringUtils.hasText(req.action())) {
            return;
        }
        try {
            PlatformAdminOperationLog row = new PlatformAdminOperationLog();
            row.setModule(trim(req.module(), 32));
            row.setAction(trim(req.action(), 32));
            row.setResourceType(trim(StringUtils.hasText(req.resourceType()) ? req.resourceType() : "unknown", 64));
            row.setResourceId(trim(req.resourceId(), 128));
            row.setRequestSummary(trim(req.requestSummary(), SUMMARY_MAX));
            row.setBeforeData(trim(req.beforeData(), SNAPSHOT_MAX));
            row.setAfterData(trim(req.afterData(), SNAPSHOT_MAX));
            row.setSuccess(req.success() ? 1 : 0);
            row.setErrorMsg(trim(req.errorMsg(), 512));
            row.setOperator(trim(req.operator(), 64));
            row.setOperatorId(req.operatorId());
            row.setClientIp(trim(req.clientIp(), 64));
            row.setCostMs(req.costMs());
            row.setCreatedAt(LocalDateTime.now());
            mapper.insert(row);
        } catch (Exception e) {
            log.warn("admin operation log insert failed: {}", e.getMessage());
        }
    }

    public PageResult<OpLogView> page(
            String module,
            String operator,
            String keyword,
            String from,
            String to,
            int pageNum,
            int pageSize) {
        int pn = Math.max(pageNum, 1);
        int ps = Math.min(Math.max(pageSize, 1), 100);

        LambdaQueryWrapper<PlatformAdminOperationLog> q = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(module)) {
            q.eq(PlatformAdminOperationLog::getModule, module.trim());
        }
        if (StringUtils.hasText(operator)) {
            q.like(PlatformAdminOperationLog::getOperator, operator.trim());
        }
        if (StringUtils.hasText(keyword)) {
            String kw = keyword.trim();
            q.and(w -> w.like(PlatformAdminOperationLog::getResourceId, kw)
                    .or().like(PlatformAdminOperationLog::getRequestSummary, kw)
                    .or().like(PlatformAdminOperationLog::getAction, kw)
                    .or().like(PlatformAdminOperationLog::getResourceType, kw));
        }
        LocalDateTime fromTs = parseTs(from);
        LocalDateTime toTs = parseTs(to);
        if (fromTs != null) {
            q.ge(PlatformAdminOperationLog::getCreatedAt, fromTs);
        }
        if (toTs != null) {
            q.le(PlatformAdminOperationLog::getCreatedAt, toTs);
        }
        q.orderByDesc(PlatformAdminOperationLog::getId);

        Long total = mapper.selectCount(q);
        long t = total == null ? 0L : total;
        q.last("LIMIT " + ((pn - 1) * ps) + "," + ps);
        List<PlatformAdminOperationLog> rows = mapper.selectList(q);
        return PageResult.of(t, pn, ps, rows.stream().map(this::toView).toList());
    }

    private OpLogView toView(PlatformAdminOperationLog r) {
        return new OpLogView(
                r.getId(),
                r.getModule(),
                r.getAction(),
                r.getResourceType(),
                r.getResourceId(),
                r.getRequestSummary(),
                r.getBeforeData(),
                r.getAfterData(),
                r.getSuccess() != null && r.getSuccess() == 1,
                r.getErrorMsg(),
                r.getOperator(),
                r.getOperatorId(),
                r.getClientIp(),
                r.getCostMs(),
                r.getCreatedAt());
    }

    private static LocalDateTime parseTs(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String s = raw.trim().replace('T', ' ');
        if (s.length() == 10) {
            s = s + " 00:00:00";
        }
        try {
            return LocalDateTime.parse(s, TS);
        } catch (DateTimeParseException e) {
            try {
                return LocalDateTime.parse(s);
            } catch (DateTimeParseException ex) {
                return null;
            }
        }
    }

    private static String trim(String s, int max) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        if (t.isEmpty()) {
            return null;
        }
        return t.length() <= max ? t : t.substring(0, max);
    }

    public record RecordRequest(
            String module,
            String action,
            String resourceType,
            String resourceId,
            String requestSummary,
            String beforeData,
            String afterData,
            boolean success,
            String errorMsg,
            String operator,
            Long operatorId,
            String clientIp,
            Integer costMs
    ) {
        public static RecordRequest ok(
                String module, String action, String resourceType, String resourceId,
                String summary, String before, String after,
                String operator, Long operatorId, String clientIp, int costMs) {
            return new RecordRequest(
                    module, action, resourceType, resourceId,
                    summary, before, after, true, null,
                    operator, operatorId, clientIp, costMs);
        }

        public static RecordRequest fail(
                String module, String action, String resourceType, String resourceId,
                String summary, String error,
                String operator, Long operatorId, String clientIp, int costMs) {
            return new RecordRequest(
                    module, action, resourceType, resourceId,
                    summary, null, null, false, error,
                    operator, operatorId, clientIp, costMs);
        }
    }

    @Schema(description = "管理端操作审计日志分页元素")
    public record OpLogView(
            @Schema(description = "操作日志主键 ID", example = "1024")
            Long id,
            @Schema(description = "业务模块：region 区划、region_l5 L5 街道、client 接入方、token 令牌、admin 管理员、cache 缓存、config 运行配置、report 上报审核", example = "region")
            String module,
            @Schema(description = "操作动作：CREATE 新建、UPDATE 修改、STATUS 改状态、UPSERT 保存、RESET 重置、RELOAD 重载、CLEAR 清理缓存、EVICT 驱逐缓存、ISSUE 签发令牌、REVOKE 吊销令牌、APPROVE 审核通过、REJECT 审核驳回、RESET_PASSWORD 重置密码", example = "CREATE")
            String action,
            @Schema(description = "资源类型：geo_region、geo_region_l5、platform_access_client、platform_access_token、platform_admin_user、platform_runtime_config、geo_cache、geo_region_report 等，未指定时为 unknown", example = "geo_region")
            String resourceType,
            @Schema(description = "资源业务主键或标识（如区划 ID、上报记录 ID、配置键、缓存清理 scope 等；可空）", example = "20006493")
            String resourceId,
            @Schema(description = "脱敏后的请求入参摘要（超出 2000 字符会截断）", example = "parentId=20000001, name=北京市, status=1")
            String requestSummary,
            @Schema(description = "变更前数据快照（JSON 或键值文本，超出 8000 字符会截断；无快照时为 null）", example = "status=1")
            String beforeData,
            @Schema(description = "变更后数据快照（JSON 或键值文本，超出 8000 字符会截断；无快照时为 null）", example = "status=1")
            String afterData,
            @Schema(description = "操作结果：true 成功，false 失败", example = "true")
            boolean success,
            @Schema(description = "失败时的错误信息（超出 512 字符会截断；成功时为 null）", example = "区划不存在")
            String errorMsg,
            @Schema(description = "操作人标识（管理员用户名、legacy-secret 或 unknown；可空）", example = "admin")
            String operator,
            @Schema(description = "操作人管理员用户 ID（传统密钥或系统操作等无对应用户时为 null）", example = "1")
            Long operatorId,
            @Schema(description = "操作来源客户端 IP（可空）", example = "10.0.0.8")
            String clientIp,
            @Schema(description = "操作耗时（毫秒，可空）", example = "35")
            Integer costMs,
            @Schema(description = "操作发生时间", example = "2026-01-15T10:30:00")
            LocalDateTime createdAt
    ) {
    }
}
