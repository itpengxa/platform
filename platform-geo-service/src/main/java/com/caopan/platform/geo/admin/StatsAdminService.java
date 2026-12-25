package com.caopan.platform.geo.admin;

import com.caopan.platform.geo.mapper.PlatformApiAccessStatMapper;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

/**
 * 数据看板聚合（GEO-002）。
 */
@Service
public class StatsAdminService {

    private final PlatformApiAccessStatMapper statMapper;

    public StatsAdminService(PlatformApiAccessStatMapper statMapper) {
        this.statMapper = statMapper;
    }

    public OverviewStats overview(LocalDate date) {
        TimeRange range = dayRange(date);
        OverviewStats stats = statMapper.selectOverview(range.from(), range.to());
        if (stats == null) {
            return new OverviewStats(0, 0, 0, 0.0);
        }
        long total = stats.totalCalls();
        long success = stats.successCalls();
        double rate = total == 0 ? 0.0 : (success * 100.0 / total);
        return new OverviewStats(total, success, stats.activeClients(), rate);
    }

    public List<ClientStatRow> byClient(LocalDate date, String granularity, String clientCode) {
        TimeRange range = dayRange(date);
        return statMapper.selectByClient(range.from(), range.to(), trim(clientCode), normalizeGranularity(granularity));
    }

    public List<TimelineRow> timeline(LocalDate date, String granularity, String clientCode) {
        TimeRange range = dayRange(date);
        return statMapper.selectTimeline(range.from(), range.to(), trim(clientCode), normalizeGranularity(granularity));
    }

    public List<HotRegionRow> hotRegions(LocalDate date, String countryCode, Integer regionLevel, int limit) {
        TimeRange range = dayRange(date);
        int lim = Math.min(Math.max(limit, 1), 100);
        String cc = StringUtils.hasText(countryCode) ? countryCode.trim().toUpperCase() : null;
        return statMapper.selectHotRegions(range.from(), range.to(), cc, regionLevel, lim);
    }

    private static TimeRange dayRange(LocalDate date) {
        LocalDate d = date == null ? LocalDate.now() : date;
        LocalDateTime from = d.atStartOfDay();
        LocalDateTime to = d.plusDays(1).atStartOfDay();
        return new TimeRange(from, to);
    }

    private static String normalizeGranularity(String g) {
        if (!StringUtils.hasText(g)) {
            return "hour";
        }
        String v = g.trim().toLowerCase();
        return switch (v) {
            case "minute", "day" -> v;
            default -> "hour";
        };
    }

    private static String trim(String s) {
        return StringUtils.hasText(s) ? s.trim() : null;
    }

    private record TimeRange(LocalDateTime from, LocalDateTime to) {
    }

    @Schema(description = "调用总览统计（按自然日聚合）")
    public record OverviewStats(
            @Schema(description = "统计日总调用次数", example = "12580")
            long totalCalls,
            @Schema(description = "统计日成功调用次数（success=1）", example = "12410")
            long successCalls,
            @Schema(description = "统计日活跃接入方数量（有调用记录的 client_code 去重数）", example = "6")
            long activeClients,
            @Schema(description = "成功率（百分比数值，0–100，成功次数/总次数×100；无调用时为 0.0）", example = "98.65")
            double successRate) {
    }

    @Schema(description = "按接入方聚合的调用统计行")
    public record ClientStatRow(
            @Schema(description = "接入方编码（调用来源；无身份调用记为 anonymous）", example = "crm")
            String clientCode,
            @Schema(description = "该接入方当日调用总次数", example = "5230")
            long callCount,
            @Schema(description = "该接入方当日成功调用次数", example = "5180")
            long successCount) {
    }

    @Schema(description = "按时间桶聚合的调用趋势行")
    public record TimelineRow(
            @Schema(description = "时间桶标签：granularity=minute 时格式为 yyyy-MM-dd HH:mm:00，hour 时为 yyyy-MM-dd HH:00:00，day 时为 yyyy-MM-dd", example = "2026-01-15 10:00:00")
            String bucket,
            @Schema(description = "该时间桶内调用总次数", example = "860")
            long callCount,
            @Schema(description = "该时间桶内成功调用次数", example = "850")
            long successCount) {
    }

    @Schema(description = "热点区划调用排行行")
    public record HotRegionRow(
            @Schema(description = "被查询的区划 ID", example = "20006493")
            Long regionId,
            @Schema(description = "区划所属国家 ISO2 代码（优先取调用统计表，缺失时回退区划主表）", example = "CN")
            String countryCode,
            @Schema(description = "区划层级（1 国家、2 省/州、3 城市、4 区县、5 街/镇；优先取调用统计表，缺失时回退区划主表）", example = "4")
            Integer level,
            @Schema(description = "区划名称（取自 geo_region 主表；L5 街镇等未关联主表时可能为 null）", example = "朝阳区")
            String name,
            @Schema(description = "该区划当日被查询次数", example = "326")
            long callCount) {
    }
}
