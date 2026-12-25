package com.caopan.platform.geo.admin;

import com.caopan.platform.common.api.Result;
import com.caopan.platform.geo.admin.StatsAdminService.ClientStatRow;
import com.caopan.platform.geo.admin.StatsAdminService.HotRegionRow;
import com.caopan.platform.geo.admin.StatsAdminService.OverviewStats;
import com.caopan.platform.geo.admin.StatsAdminService.TimelineRow;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * 数据看板 API（GEO-002）。
 */
@Tag(name = "管理端-调用统计", description = "API 调用统计：总览、按客户端、时间线、热门区划")
@RestController
@RequestMapping("/admin/platform/v1/stats")
public class StatsAdminController {

    private final StatsAdminService statsAdminService;

    public StatsAdminController(StatsAdminService statsAdminService) {
        this.statsAdminService = statsAdminService;
    }

    @Operation(summary = "查询调用统计总览",
            description = "统计指定自然日（当日 00:00:00 至次日 00:00:00，左闭右开）的 API 调用总览：totalCalls（总调用数）、successCalls（成功数）、"
                    + "activeClients（活跃接入方数）、successRate（成功率百分比，总调用为 0 时为 0.0）。date 缺省取服务器当天。"
                    + "需管理端鉴权，未鉴权返回 HTTP 401（业务码 40101）。")
    @GetMapping("/overview")
    public Result<OverviewStats> overview(
            @Parameter(description = "统计日期，ISO 日期格式 yyyy-MM-dd，缺省为当天", example = "2026-12-01")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return Result.ok(statsAdminService.overview(date));
    }

    @Operation(summary = "按接入方统计调用量",
            description = "按接入方聚合指定自然日的调用量与成功数，按调用量降序返回。clientCode 可选，精确匹配。"
                    + "granularity 仅做小写归一化（minute/hour/day，其他值按 hour 处理），按接入方聚合结果不受粒度影响。"
                    + "返回 List<ClientStatRow>（clientCode、callCount、successCount）。需管理端鉴权，未鉴权返回 HTTP 401（业务码 40101）。")
    @GetMapping("/by-client")
    public Result<List<ClientStatRow>> byClient(
            @Parameter(description = "统计日期，ISO 日期格式 yyyy-MM-dd，缺省为当天", example = "2026-12-01")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @Parameter(description = "时间粒度：minute/hour/day，缺省 hour；其他值按 hour 处理", example = "hour", required = false)
            @RequestParam(required = false, defaultValue = "hour") String granularity,
            @Parameter(description = "接入方编码，精确匹配，可空", example = "partner-a")
            @RequestParam(required = false) String clientCode) {
        return Result.ok(statsAdminService.byClient(date, granularity, clientCode));
    }

    @Operation(summary = "查询调用量时间线",
            description = "按时间桶聚合指定自然日的调用量与成功数，按时间桶升序返回。granularity 支持 minute（分钟桶，yyyy-MM-dd HH:mm:00）、"
                    + "hour（小时桶，yyyy-MM-dd HH:00:00，默认）、day（天桶，yyyy-MM-dd），其他值按 hour 处理；clientCode 可选，精确匹配。"
                    + "返回 List<TimelineRow>（bucket、callCount、successCount）。需管理端鉴权，未鉴权返回 HTTP 401（业务码 40101）。")
    @GetMapping("/timeline")
    public Result<List<TimelineRow>> timeline(
            @Parameter(description = "统计日期，ISO 日期格式 yyyy-MM-dd，缺省为当天", example = "2026-12-01")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @Parameter(description = "时间粒度：minute=分钟，hour=小时（默认），day=天；其他值按 hour 处理", example = "hour", required = false)
            @RequestParam(required = false, defaultValue = "hour") String granularity,
            @Parameter(description = "接入方编码，精确匹配，可空", example = "partner-a")
            @RequestParam(required = false) String clientCode) {
        return Result.ok(statsAdminService.timeline(date, granularity, clientCode));
    }

    @Operation(summary = "查询热门区划排行",
            description = "统计指定自然日被调用最多的区划 Top N（按调用量降序），仅统计 regionId 非空的调用记录。countryCode 去空格转大写后精确匹配；"
                    + "level 按区划层级过滤（事实表有维度时直接过滤，未回填时回退区划表）；limit 默认 20，限制在 1–100。"
                    + "返回 List<HotRegionRow>（regionId、countryCode、level、name、callCount）。需管理端鉴权，未鉴权返回 HTTP 401（业务码 40101）。")
    @GetMapping("/hot-regions")
    public Result<List<HotRegionRow>> hotRegions(
            @Parameter(description = "统计日期，ISO 日期格式 yyyy-MM-dd，缺省为当天", example = "2026-12-01")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @Parameter(description = "国家 ISO2 码，去空格转大写后精确匹配，可空", example = "CN")
            @RequestParam(required = false) String countryCode,
            @Parameter(description = "区划层级过滤：1=国家，2=省，3=市，4=区县，5=街道，可空", example = "3")
            @RequestParam(required = false) Integer level,
            @Parameter(description = "返回条数上限，默认 20；范围 1–100，超出自动收敛", example = "20", required = false)
            @RequestParam(defaultValue = "20") int limit) {
        return Result.ok(statsAdminService.hotRegions(date, countryCode, level, limit));
    }
}
