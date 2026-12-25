package com.caopan.platform.geo.admin;

import com.caopan.platform.common.api.Result;
import com.caopan.platform.geo.admin.AdminOperationLogService.RecordRequest;
import com.caopan.platform.geo.admin.support.AdminOperatorResolver;
import com.caopan.platform.geo.config.runtime.RuntimeConfigService;
import com.caopan.platform.geo.config.runtime.RuntimeConfigService.ConfigItemView;
import com.caopan.platform.geo.config.runtime.RuntimeConfigService.ConfigWriteItem;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 运行时配置管理 API（yml 默认 + DB 覆盖 + 热生效）。
 */
@Tag(name = "管理端-运行配置", description = "运行配置：列表、分组、保存、新增、重置、重载")
@RestController
@RequestMapping("/admin/platform/v1/configs")
public class RuntimeConfigAdminController {

    private final RuntimeConfigService runtimeConfigService;
    private final AdminOperationLogService operationLogService;
    private final AdminOperatorResolver operatorResolver;

    public RuntimeConfigAdminController(
            RuntimeConfigService runtimeConfigService,
            AdminOperationLogService operationLogService,
            AdminOperatorResolver operatorResolver) {
        this.runtimeConfigService = runtimeConfigService;
        this.operationLogService = operationLogService;
        this.operatorResolver = operatorResolver;
    }

    @Operation(summary = "查询全部运行配置",
            description = "返回按分组组织的全部运行配置（yml 默认值 + DB 覆盖值 + DB 中未在静态注册表内的自定义配置），结构为 {\"groups\":{\"report\":[...],\"rate-limit\":[...],...}}。"
                    + "每个配置项含 key、group、valueType、secret、hotReload、writable、description、min、max、enums、value、hasValue、masked、overridden、source（DEFAULT/DB/CUSTOM）、custom；敏感项 value 脱敏为 ******（无值时为空串）。"
                    + "需管理端鉴权，未鉴权返回 HTTP 401（业务码 40101）。")
    @GetMapping
    public Result<Map<String, Object>> list() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("groups", runtimeConfigService.listGrouped());
        return Result.ok(data);
    }

    @Operation(summary = "按分组查询运行配置",
            description = "返回指定分组下的配置项列表（ConfigItemView），分组不存在时返回空列表而非错误。内置分组包括 report、rate-limit、auth、access-log、admin、cache，"
                    + "自定义配置分组取决于新增时的 group。敏感项 value 脱敏为 ******（无值时为空串）。需管理端鉴权，未鉴权返回 HTTP 401（业务码 40101）。")
    @GetMapping("/{group}")
    public Result<List<ConfigItemView>> listGroup(
            @Parameter(description = "配置分组名，如 report、rate-limit、auth、access-log、admin、cache 或自定义分组", example = "report", required = true)
            @PathVariable String group) {
        return Result.ok(runtimeConfigService.listGroup(group));
    }

    @Operation(summary = "批量保存运行配置",
            description = "批量写入运行配置（UPSERT）：写入 DB 覆盖值、记录审计、重新加载并广播其他实例。items 为空返回业务码 40000；逐项处理：key 为空跳过；"
                    + "key 未注册或为只读项返回业务码 40000；value 为 null 跳过；secret 项 value 传空串表示保持不变；value 为 __CLEAR__ 时重置为默认值；"
                    + "其余按类型校验并规范化（BOOL 仅 true/false；INT/LONG/DOUBLE 需可解析且在 min/max 范围内；枚举项需在 enums 内），非法返回业务码 40000；"
                    + "与当前生效值相同则跳过。在线环境敏感项加密未就绪时写入返回业务码 40000。返回 needRestart（需重启才生效的配置键列表）与最新 groups。"
                    + "需管理端鉴权，未鉴权返回 HTTP 401（业务码 40101）。")
    @PutMapping
    public Result<Map<String, Object>> save(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "批量保存请求体（SaveRequest）。字段：items（必填，非空配置项数组；每项 ConfigWriteItem 含 key=配置键、value=配置值字符串；"
                            + "secret 项 value 传空串表示不修改，value 传 __CLEAR__ 表示重置为默认值）。"
                            + "示例 JSON：{\"items\":[{\"key\":\"platform.geo.report.auto-create-enabled\",\"value\":\"true\"},{\"key\":\"platform.geo.report.max-parent-distance-km\",\"value\":\"50\"}]}",
                    required = true)
            @RequestBody SaveRequest body,
            HttpServletRequest request) {
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        List<ConfigWriteItem> items = body == null || body.items() == null ? List.of() : body.items();
        String keys = items.stream()
                .filter(i -> i != null && i.key() != null)
                .map(ConfigWriteItem::key)
                .collect(Collectors.joining(","));
        try {
            List<String> needRestart = runtimeConfigService.save(items, op.operator());
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.ok(
                    "config", "UPSERT", "platform_runtime_config",
                    keys.length() > 120 ? keys.substring(0, 120) : keys,
                    "keys=[" + keys + "], count=" + items.size()
                            + (needRestart.isEmpty() ? "" : ", needRestart=" + needRestart),
                    null, null,
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("needRestart", needRestart);
            data.put("groups", runtimeConfigService.listGrouped());
            return Result.ok(data);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.fail(
                    "config", "UPSERT", "platform_runtime_config",
                    keys.length() > 120 ? keys.substring(0, 120) : keys,
                    "keys=[" + keys + "]", e.getMessage(),
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            throw e;
        }
    }

    @Operation(summary = "新增自定义运行配置",
            description = "在 DB 新增自定义配置项并立即热生效、广播其他实例。key 必填，须匹配 ^[A-Za-z][A-Za-z0-9._-]{2,127}$，且不能是内置 key 或已存在 key（否则业务码 40000）；group 必填（去空格）；"
                    + "valueType 可空，默认 STRING，支持 STRING/BOOL/INT/LONG/DOUBLE/SECRET（未知类型按 STRING 处理）；value 可空，默认空串，按类型校验规范化（BOOL/数值非法返回业务码 40000）；"
                    + "description 可空，缺省取 key；secret 可空，true 或 valueType=SECRET 时按敏感项加密存储并脱敏展示。返回最新 groups（不返回 needRestart）。"
                    + "在线环境敏感项加密未就绪时返回业务码 40000；未鉴权返回 HTTP 401（业务码 40101）。")
    @PostMapping("/create")
    public Result<Map<String, Object>> create(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "新增自定义配置请求体（CreateConfigRequest）。字段：key（必填，3–128 位，以字母开头，可含字母/数字/点/下划线/连字符，且不得与内置或已有 key 重复）；"
                            + "group（必填，分组名）；valueType（可空，STRING/BOOL/INT/LONG/DOUBLE/SECRET，缺省 STRING）；value（可空，配置值字符串，按 valueType 校验）；"
                            + "description（可空，说明，缺省取 key）；secret（可空，是否敏感项）。"
                            + "示例 JSON：{\"key\":\"platform.geo.custom.demo\",\"group\":\"custom\",\"valueType\":\"STRING\",\"value\":\"demo\",\"description\":\"演示配置\",\"secret\":false}",
                    required = true)
            @RequestBody RuntimeConfigService.CreateConfigRequest body,
            HttpServletRequest request) {
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        String key = body == null ? null : body.key();
        try {
            runtimeConfigService.createCustom(body, op.operator());
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.ok(
                    "config", "CREATE", "platform_runtime_config", key,
                    "key=" + key + ", group=" + (body == null ? null : body.group())
                            + ", type=" + (body == null ? null : body.valueType())
                            + (body != null && Boolean.TRUE.equals(body.secret()) ? ", secret=***" : ""),
                    null, null,
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("groups", runtimeConfigService.listGrouped());
            return Result.ok(data);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.fail(
                    "config", "CREATE", "platform_runtime_config", key,
                    "key=" + key, e.getMessage(),
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            throw e;
        }
    }

    @Operation(summary = "重置运行配置为默认值",
            description = "将指定配置键的 DB 覆盖值删除并恢复为 yml 默认值，随后重新加载并广播其他实例。keys 为空返回业务码 40000；任一 key 未注册或不存在返回业务码 40000。"
                    + "返回最新 groups（不返回 needRestart），并记录审计与操作日志。需管理端鉴权，未鉴权返回 HTTP 401（业务码 40101）。")
    @PostMapping("/reset")
    public Result<Map<String, Object>> reset(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "重置运行配置请求体（ResetRequest）。字段：keys（必填，非空配置键数组，如 platform.geo.report.auto-create-enabled）。"
                            + "示例 JSON：{\"keys\":[\"platform.geo.report.auto-create-enabled\",\"platform.geo.report.max-parent-distance-km\"]}",
                    required = true)
            @RequestBody ResetRequest body,
            HttpServletRequest request) {
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        List<String> keys = body == null || body.keys() == null ? List.of() : body.keys();
        String keyJoined = String.join(",", keys);
        try {
            runtimeConfigService.reset(keys, op.operator());
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.ok(
                    "config", "RESET", "platform_runtime_config",
                    keyJoined.length() > 120 ? keyJoined.substring(0, 120) : keyJoined,
                    "keys=[" + keyJoined + "]",
                    null, null,
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("groups", runtimeConfigService.listGrouped());
            return Result.ok(data);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.fail(
                    "config", "RESET", "platform_runtime_config",
                    keyJoined.length() > 120 ? keyJoined.substring(0, 120) : keyJoined,
                    "keys=[" + keyJoined + "]", e.getMessage(),
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            throw e;
        }
    }

    @Operation(summary = "重载运行配置",
            description = "从 yml 默认值与 DB 覆盖重新加载本机全部运行配置，并应用缓存开关（L1 关闭时清空本机缓存）；不广播其他实例。"
                    + "DB 不可用时记录告警并退回 yml 默认值，不抛错。返回 data=null 的成功结果并记录操作日志。"
                    + "需管理端鉴权，未鉴权返回 HTTP 401（业务码 40101）。")
    @PostMapping("/reload")
    public Result<Void> reload(HttpServletRequest request) {
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        try {
            runtimeConfigService.reloadFromDb();
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.ok(
                    "config", "RELOAD", "platform_runtime_config", null,
                    "reloadFromDb", null, null,
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            return Result.ok(null);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            operationLogService.record(RecordRequest.fail(
                    "config", "RELOAD", "platform_runtime_config", null,
                    "reloadFromDb", e.getMessage(),
                    op.operator(), op.operatorId(), op.clientIp(), cost));
            throw e;
        }
    }

    @Schema(description = "批量保存运行配置请求体")
    public record SaveRequest(
            @Schema(description = "待保存的配置项列表，不可为空；每项含 key（配置键）与 value（配置值字符串；secret 项空串表示保持不变，__CLEAR__ 表示重置默认值）",
                    example = "[{\"key\":\"platform.geo.report.auto-create-enabled\",\"value\":\"true\"}]",
                    requiredMode = Schema.RequiredMode.REQUIRED)
            List<ConfigWriteItem> items) {
    }

    @Schema(description = "重置运行配置请求体")
    public record ResetRequest(
            @Schema(description = "待重置为默认值的配置键列表，不可为空", example = "[\"platform.geo.report.auto-create-enabled\"]",
                    requiredMode = Schema.RequiredMode.REQUIRED)
            List<String> keys) {
    }
}
