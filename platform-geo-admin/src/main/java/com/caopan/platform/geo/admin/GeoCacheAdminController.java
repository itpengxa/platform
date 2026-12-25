package com.caopan.platform.geo.admin;

import com.caopan.platform.common.api.Result;
import com.caopan.platform.geo.admin.AdminOperationLogService.RecordRequest;
import com.caopan.platform.geo.admin.support.AdminOperatorResolver;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 地理数据缓存管理 API（L1 + L2 + 集群广播）。
 */
@Tag(name = "管理端-缓存运维", description = "三级缓存统计、键类型、查询、构建键、清理、驱逐")
@RestController
@RequestMapping("/admin/geo/v1/cache")
public class GeoCacheAdminController {

    private final GeoCacheAdminService cacheAdminService;
    private final AdminOperationLogService operationLogService;
    private final AdminOperatorResolver operatorResolver;

    public GeoCacheAdminController(
            GeoCacheAdminService cacheAdminService,
            AdminOperationLogService operationLogService,
            AdminOperatorResolver operatorResolver) {
        this.cacheAdminService = cacheAdminService;
        this.operationLogService = operationLogService;
        this.operatorResolver = operatorResolver;
    }

    @Operation(summary = "查询缓存统计信息",
            description = "返回当前实例的缓存运行状态：instanceId、redisEnabled（L2 Redis 开关）、l1Enabled（本机 L1 开关）、broadcastAvailable（集群广播可用性）、"
                    + "localEstimatedSize（本机 L1 估算条目数）、supportedScopes（ALL/COUNTRY/REGION/KEYS）、dataPatterns（按模式清理的 Redis key 模式）与 keyTypes（缓存键目录）。"
                    + "需管理端鉴权，未鉴权返回 HTTP 401（业务码 40101）。")
    @GetMapping("/stats")
    public Result<Map<String, Object>> stats() {
        return Result.ok(cacheAdminService.stats());
    }

    @Operation(summary = "查询缓存键类型目录",
            description = "返回全部地理数据缓存业务键类型（countries、children、path、region、tree、rev、postal、search、ip）的 code、name、label、"
                    + "key 模板 template、scanPattern、变量名 variableName 及参数定义 params（含参数名、说明、是否必填）。"
                    + "需管理端鉴权，未鉴权返回 HTTP 401（业务码 40101）。")
    @GetMapping("/key-types")
    public Result<List<Map<String, Object>>> keyTypes() {
        return Result.ok(cacheAdminService.listKeyTypes());
    }

    @Operation(summary = "构建缓存键",
            description = "按业务类型 code 与参数表拼装完整 Redis key。type 支持 countries、children、path、region、tree、rev、postal、search、ip（大小写不敏感，也接受枚举名）。"
                    + "各类型参数：countries→keyword 可空；children→parentId；path/region→id；tree→countryCode（可选 rootId、depth）；rev→gridLat、gridLon（可选 countryCode、lang）；"
                    + "postal→countryCode、city（可选 limit 1–100，默认 20）；search→countryCode、keyword（2–64 位且不含 %/_，可选 level 1–5、limit 1–100）；ip→ip（可选 lang）。"
                    + "返回 {\"key\":\"完整缓存键\"}。类型未知或参数不合法返回业务码 40000；未鉴权返回 HTTP 401（业务码 40101）。")
    @PostMapping("/build-key")
    public Result<Map<String, String>> buildKey(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "构建缓存键请求体。字段：type（必填，缓存键类型 code，如 countries、children、path、region、tree、rev、postal、search、ip）；"
                            + "params（参数表 Map<String,String>，键值随 type 不同，如 region 需 id、search 需 countryCode+keyword、tree 需 countryCode；countries 可省略）。"
                            + "示例 JSON：{\"type\":\"region\",\"params\":{\"id\":\"1001\"}}",
                    required = true)
            @RequestBody BuildKeyRequest body) {
        String key = cacheAdminService.buildKey(
                body == null ? null : body.type(),
                body == null ? null : body.params());
        return Result.ok(Map.of("key", key));
    }

    @Operation(summary = "按缓存键查询缓存内容",
            description = "按完整 Redis key 只读检查缓存内容（不回源数据库），返回 key、L1/L2 命中状态（l1Present、l2Present、l1Negative、l2Negative）、"
                    + "found、来源 source、缓存值 l1Value/l2Value 等检查字段；Redis 异常时附带 l2Error 且不抛错。"
                    + "key 缺失/空白或不是地理数据缓存键（GeoCacheKeys.isGeoDataKey 校验失败）返回业务码 40000；未鉴权返回 HTTP 401（业务码 40101）。")
    @GetMapping("/query")
    public Result<Map<String, Object>> queryGet(
            @Parameter(description = "完整缓存键，须为地理数据缓存键，如 platform:geo:region:1001；可空，缺失或空白返回业务码 40000",
                    example = "platform:geo:region:1001", required = false)
            @RequestParam(required = false) String key) {
        return Result.ok(cacheAdminService.inspectKey(key, null, null));
    }

    @Operation(summary = "按键或类型查询缓存内容",
            description = "只读检查缓存内容（不回源数据库），支持两种方式：直接传 key；或传 type + params 先按业务模板拼装 key 再查询（key 优先）。"
                    + "最终 key 不能为空且必须为地理数据缓存键。返回缓存的 L1/L2 命中状态、来源、缓存值等检查字段。"
                    + "key 缺失且无法由 type/params 拼出、类型未知、参数非法或非地理数据键返回业务码 40000；未鉴权返回 HTTP 401（业务码 40101）。")
    @PostMapping("/query")
    public Result<Map<String, Object>> queryPost(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "缓存查询请求体（可空）。字段：key（完整缓存键，优先使用，示例 platform:geo:region:1001）；"
                            + "type（缓存键类型 code，key 为空时用于拼装，如 region、tree、search）；params（类型参数表，type 非空时使用，如 {\"id\":\"1001\"}）。"
                            + "示例 JSON：{\"key\":\"platform:geo:region:1001\"}",
                    required = false)
            @RequestBody(required = false) QueryRequest body) {
        return Result.ok(cacheAdminService.inspectKey(
                body == null ? null : body.key(),
                body == null ? null : body.type(),
                body == null ? null : body.params()));
    }

    @Operation(summary = "按范围清理地理缓存",
            description = "清理 Redis L2 缓存并广播失效本机/集群 L1 缓存。scope 必填、大小写不敏感：ALL=清理全部地理缓存模式；"
                    + "COUNTRY=按 2 位 ISO2 国家码清理树/国家/邮编/搜索关联键（countryCode 必填且长度为 2，否则业务码 40000）；"
                    + "REGION=按 regionId（必填且 >0）及可选 parentId、countryCode 精确清理关联键；不支持 KEYS（请使用 /evict）。"
                    + "dryRun=true 时只统计匹配键数，不删除、不广播、不记操作日志。返回 ClearResult（scope、dryRun、deletedRedisKeys、localL1Cleared、broadcast、instanceId、elapsedMs）。"
                    + "scope 非法或必填参数缺失返回业务码 40000；未鉴权返回 HTTP 401（业务码 40101）。")
    @PostMapping("/clear")
    public Result<GeoCacheAdminService.ClearResult> clear(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "缓存清理请求体（ClearRequest）。字段：scope（必填，ALL / COUNTRY / REGION，大小写不敏感）；"
                            + "countryCode（COUNTRY 必填，2 位 ISO2 国家码；REGION 可选）；regionId（REGION 必填，正整数区划 ID）；"
                            + "parentId（REGION 可选，父区划 ID）；dryRun（可空，true=仅预演统计不执行，默认 false）。"
                            + "示例 JSON：{\"scope\":\"REGION\",\"regionId\":1001,\"parentId\":1000,\"countryCode\":\"CN\",\"dryRun\":false}",
                    required = true)
            @RequestBody GeoCacheAdminService.ClearRequest body,
            HttpServletRequest request) {
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        boolean dryRun = body != null && Boolean.TRUE.equals(body.dryRun());
        try {
            GeoCacheAdminService.ClearResult result = cacheAdminService.clear(body, op.operator());
            int cost = (int) (System.currentTimeMillis() - start);
            if (!dryRun) {
                operationLogService.record(RecordRequest.ok(
                        "cache", "CLEAR", "geo_cache",
                        body == null ? null : body.scope(),
                        "scope=" + (body == null ? null : body.scope())
                                + ", country=" + (body == null ? null : body.countryCode())
                                + ", regionId=" + (body == null ? null : body.regionId())
                                + ", deleted=" + result.deletedRedisKeys()
                                + ", broadcast=" + result.broadcast(),
                        null, null,
                        op.operator(), op.operatorId(), op.clientIp(), cost));
            }
            return Result.ok(result);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            if (!dryRun) {
                operationLogService.record(RecordRequest.fail(
                        "cache", "CLEAR", "geo_cache",
                        body == null ? null : body.scope(),
                        "scope=" + (body == null ? null : body.scope()),
                        e.getMessage(),
                        op.operator(), op.operatorId(), op.clientIp(), cost));
            }
            throw e;
        }
    }

    @Operation(summary = "按缓存键驱逐缓存",
            description = "按精确 key 列表驱逐缓存：先过滤出合法地理数据键并去重，删除 Redis L2 对应键、失效本机 L1 并广播集群失效；"
                    + "非地理数据键会被忽略，过滤后无有效键返回业务码 40000。dryRun=true 时只统计将删除的键数，不删除、不广播、不记操作日志。"
                    + "返回 ClearResult（scope=KEYS、dryRun、deletedRedisKeys、localL1Cleared、broadcast、instanceId、elapsedMs）。"
                    + "keys 为空或全部非法返回业务码 40000；未鉴权返回 HTTP 401（业务码 40101）。")
    @PostMapping("/evict")
    public Result<GeoCacheAdminService.ClearResult> evict(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "缓存驱逐请求体（EvictRequest）。字段：keys（必填，非空字符串数组，完整地理数据缓存键，非法/非地理键会被忽略，如 platform:geo:region:1001）；"
                            + "dryRun（可空，true=仅预演统计不删除，默认 false）。"
                            + "示例 JSON：{\"keys\":[\"platform:geo:region:1001\"],\"dryRun\":false}",
                    required = true)
            @RequestBody EvictRequest body,
            HttpServletRequest request) {
        AdminOperatorResolver.Resolved op = operatorResolver.resolve(request);
        long start = System.currentTimeMillis();
        boolean dryRun = body != null && Boolean.TRUE.equals(body.dryRun());
        List<String> keys = body == null ? null : body.keys();
        String keySummary = keys == null ? "" : keys.stream().limit(20).collect(Collectors.joining(","));
        if (keys != null && keys.size() > 20) {
            keySummary = keySummary + ",...(" + keys.size() + ")";
        }
        try {
            GeoCacheAdminService.ClearResult result =
                    cacheAdminService.evictKeys(keys, dryRun, op.operator());
            int cost = (int) (System.currentTimeMillis() - start);
            if (!dryRun) {
                operationLogService.record(RecordRequest.ok(
                        "cache", "EVICT", "geo_cache",
                        keys != null && keys.size() == 1 ? keys.get(0) : ("count=" + (keys == null ? 0 : keys.size())),
                        "keys=[" + keySummary + "], deleted=" + result.deletedRedisKeys(),
                        null, null,
                        op.operator(), op.operatorId(), op.clientIp(), cost));
            }
            return Result.ok(result);
        } catch (RuntimeException e) {
            int cost = (int) (System.currentTimeMillis() - start);
            if (!dryRun) {
                operationLogService.record(RecordRequest.fail(
                        "cache", "EVICT", "geo_cache", null,
                        "keys=[" + keySummary + "]", e.getMessage(),
                        op.operator(), op.operatorId(), op.clientIp(), cost));
            }
            throw e;
        }
    }

    @Schema(description = "按精确键驱逐缓存的请求体")
    public record EvictRequest(
            @Schema(description = "待驱逐的完整缓存键列表，必填且非空；仅地理数据键生效，其余会被忽略",
                    example = "[\"platform:geo:region:1001\"]", requiredMode = Schema.RequiredMode.REQUIRED)
            List<String> keys,
            @Schema(description = "是否仅预演（true=只统计不删除/不广播/不记日志），可空，默认 false", example = "false")
            Boolean dryRun) {
    }

    @Schema(description = "构建缓存键的请求体")
    public record BuildKeyRequest(
            @Schema(description = "缓存键类型 code，必填；支持 countries、children、path、region、tree、rev、postal、search、ip（大小写不敏感）",
                    example = "region", requiredMode = Schema.RequiredMode.REQUIRED)
            String type,
            @Schema(description = "缓存键参数表，可为空对象；键值随 type 不同（如 region 需 id；search 需 countryCode、keyword；postal 需 countryCode、city）",
                    example = "{\"id\":\"1001\"}")
            Map<String, String> params) {
    }

    @Schema(description = "缓存内容查询请求体：可传完整 key，或传 type + params 拼装 key")
    public record QueryRequest(
            @Schema(description = "完整地理数据缓存键，优先使用；为空时按 type + params 拼装", example = "platform:geo:region:1001")
            String key,
            @Schema(description = "缓存键类型 code，仅在 key 为空时用于拼装，如 region、tree、search", example = "region")
            String type,
            @Schema(description = "缓存键参数表，仅在 type 非空时使用，如 {\"id\":\"1001\"}", example = "{\"id\":\"1001\"}")
            Map<String, String> params) {
    }
}
