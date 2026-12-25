package com.caopan.platform.geo.admin;

import com.caopan.platform.common.api.PageResult;
import com.caopan.platform.common.api.Result;
import com.caopan.platform.geo.admin.AdminOperationLogService.OpLogView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端操作日志查询。
 */
@Tag(name = "管理端-操作日志", description = "管理端写操作审计日志分页查询")
@RestController
@RequestMapping("/admin/platform/v1/operation-logs")
public class OperationLogAdminController {

    private final AdminOperationLogService operationLogService;

    public OperationLogAdminController(AdminOperationLogService operationLogService) {
        this.operationLogService = operationLogService;
    }

    @Operation(summary = "分页查询操作日志",
            description = "按模块、操作人、关键词、时间范围分页查询管理端写操作审计日志，按 id 倒序。pageNum 小于 1 时按 1 处理；pageSize 默认 10，限制在 1–100。"
                    + "module 去空格后精确匹配；operator 模糊匹配；keyword 模糊匹配 resourceId、requestSummary、action、resourceType；"
                    + "from/to 支持 yyyy-MM-dd HH:mm:ss、yyyy-MM-dd（按当日 00:00:00 处理）或 ISO 本地日期时间，格式无法解析时静默忽略该条件。"
                    + "返回 PageResult<OpLogView>（含模块、动作、资源类型/ID、请求摘要、前后快照、成功标记、错误信息、操作人、操作人 ID、客户端 IP、耗时、创建时间）。"
                    + "需管理端鉴权，未鉴权返回 HTTP 401（业务码 40101）。")
    @GetMapping
    public Result<PageResult<OpLogView>> page(
            @Parameter(description = "模块，去空格后精确匹配：client、token、admin、region、region_l5、report、cache、config，可空", example = "region")
            @RequestParam(required = false) String module,
            @Parameter(description = "操作人用户名，模糊匹配，可空", example = "admin")
            @RequestParam(required = false) String operator,
            @Parameter(description = "关键词，模糊匹配资源 ID、请求摘要、动作、资源类型，可空", example = "CREATE")
            @RequestParam(required = false) String keyword,
            @Parameter(description = "开始时间（含），支持 yyyy-MM-dd HH:mm:ss、yyyy-MM-dd 或 ISO 日期时间，可空", example = "2026-12-01 00:00:00")
            @RequestParam(required = false) String from,
            @Parameter(description = "结束时间（含），支持 yyyy-MM-dd HH:mm:ss、yyyy-MM-dd 或 ISO 日期时间；仅日期时按当日 00:00:00 处理，可空", example = "2026-12-31 23:59:59")
            @RequestParam(required = false) String to,
            @Parameter(description = "页码，从 1 开始；小于 1 按 1 处理", example = "1", required = false)
            @RequestParam(defaultValue = "1") int pageNum,
            @Parameter(description = "每页条数，默认 10；范围 1–100，超出自动收敛", example = "10", required = false)
            @RequestParam(defaultValue = "10") int pageSize) {
        return Result.ok(operationLogService.page(module, operator, keyword, from, to, pageNum, pageSize));
    }
}
