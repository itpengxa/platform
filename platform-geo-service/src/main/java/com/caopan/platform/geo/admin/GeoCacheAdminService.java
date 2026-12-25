package com.caopan.platform.geo.admin;

import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.geo.cache.CacheInvalidationBroadcaster;
import com.caopan.platform.geo.cache.CacheInvalidationMessage;
import com.caopan.platform.geo.cache.GeoCacheKeyType;
import com.caopan.platform.geo.cache.GeoCacheKeys;
import com.caopan.platform.geo.cache.TieredCache;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 管理端地理数据缓存清理（L2 Redis + 本机/集群 L1）。
 */
@Service
public class GeoCacheAdminService {

    private static final Logger log = LoggerFactory.getLogger(GeoCacheAdminService.class);

    private final TieredCache tieredCache;
    private final CacheInvalidationBroadcaster broadcaster;

    public GeoCacheAdminService(TieredCache tieredCache, CacheInvalidationBroadcaster broadcaster) {
        this.tieredCache = tieredCache;
        this.broadcaster = broadcaster;
    }

    @PostConstruct
    public void bindBroadcastHandler() {
        broadcaster.setOnRemoteInvalidate(this::applyLocalFromBroadcast);
    }

    public Map<String, Object> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("instanceId", broadcaster.instanceId());
        m.put("redisEnabled", tieredCache.redisEnabled());
        m.put("l1Enabled", tieredCache.localEnabled());
        m.put("broadcastAvailable", broadcaster.isBroadcastAvailable());
        m.put("localEstimatedSize", tieredCache.localEstimatedSize());
        m.put("supportedScopes", List.of(
                CacheInvalidationMessage.SCOPE_ALL,
                CacheInvalidationMessage.SCOPE_COUNTRY,
                CacheInvalidationMessage.SCOPE_REGION,
                CacheInvalidationMessage.SCOPE_KEYS));
        m.put("dataPatterns", GeoCacheKeys.DATA_CLEAR_PATTERNS);
        m.put("keyTypes", GeoCacheKeys.catalog());
        return m;
    }

    /** 查询全部缓存业务变量名称与 key 模板。 */
    public List<Map<String, Object>> listKeyTypes() {
        return GeoCacheKeys.catalog();
    }

    /** 按业务枚举 + 参数拼装完整 key。 */
    public String buildKey(String typeCode, Map<String, String> params) {
        GeoCacheKeyType type = GeoCacheKeyType.fromCode(typeCode);
        if (type == null) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        try {
            return type.buildKey(params);
        } catch (RuntimeException e) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
    }

    /**
     * 按精确 key 只读查询缓存内容（不回源 DB）。
     * 支持直接传 key，或传业务枚举 type + params 拼装后再查。
     */
    public Map<String, Object> inspectKey(String key, String typeCode, Map<String, String> params) {
        String resolved = key;
        if (!StringUtils.hasText(resolved) && StringUtils.hasText(typeCode)) {
            resolved = buildKey(typeCode, params);
        }
        if (!StringUtils.hasText(resolved)) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        resolved = resolved.trim();
        if (!GeoCacheKeys.isGeoDataKey(resolved)) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return tieredCache.inspect(resolved);
    }

    public ClearResult clear(ClearRequest req, String operator) {
        if (req == null || !StringUtils.hasText(req.scope())) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        String scope = req.scope().trim().toUpperCase();
        boolean dryRun = Boolean.TRUE.equals(req.dryRun());
        long start = System.currentTimeMillis();

        List<String> patterns = new ArrayList<>();
        List<String> exactKeys = new ArrayList<>();
        switch (scope) {
            case CacheInvalidationMessage.SCOPE_ALL -> patterns.addAll(GeoCacheKeys.DATA_CLEAR_PATTERNS);
            case CacheInvalidationMessage.SCOPE_COUNTRY -> {
                if (!StringUtils.hasText(req.countryCode()) || req.countryCode().trim().length() != 2) {
                    throw new BizException(ErrorCode.PARAM_INVALID);
                }
                String cc = req.countryCode().trim().toUpperCase();
                patterns.add(GeoCacheKeys.treeCountryPattern(cc));
                patterns.add(GeoCacheKeys.PATTERN_COUNTRIES);
                patterns.add(GeoCacheKeys.postalCountryPattern(cc));
                patterns.add(GeoCacheKeys.searchCountryPattern(cc));
            }
            case CacheInvalidationMessage.SCOPE_REGION -> {
                if (req.regionId() == null || req.regionId() <= 0) {
                    throw new BizException(ErrorCode.PARAM_INVALID);
                }
                exactKeys.addAll(buildRegionKeys(req.regionId(), req.parentId(), req.countryCode()));
            }
            default -> throw new BizException(ErrorCode.PARAM_INVALID);
        }

        long matchedOrDeleted;
        if (!exactKeys.isEmpty()) {
            matchedOrDeleted = dryRun
                    ? exactKeys.stream().filter(GeoCacheKeys::isGeoDataKey).count()
                    : tieredCache.deleteRedisKeysExact(exactKeys, false);
            if (!dryRun) {
                tieredCache.invalidateLocal(exactKeys);
            }
        } else {
            if (dryRun) {
                matchedOrDeleted = tieredCache.scanRedisKeys(patterns).size();
            } else {
                matchedOrDeleted = tieredCache.clearRedisByPatterns(patterns, false);
                if (CacheInvalidationMessage.SCOPE_ALL.equals(scope)) {
                    tieredCache.invalidateLocalAll();
                } else {
                    // COUNTRY：本机无法按前缀枚举 L1，直接全清 L1（仅 geo 缓存）
                    tieredCache.invalidateLocalAll();
                }
            }
        }

        boolean broadcast = false;
        if (!dryRun) {
            CacheInvalidationMessage msg = new CacheInvalidationMessage(
                    broadcaster.instanceId(),
                    scope,
                    req.countryCode() == null ? null : req.countryCode().trim().toUpperCase(),
                    req.regionId(),
                    req.parentId(),
                    exactKeys.isEmpty() ? null : List.copyOf(exactKeys),
                    System.currentTimeMillis());
            broadcaster.publish(msg);
            broadcast = broadcaster.isBroadcastAvailable();
            log.info("geo cache cleared, scope={}, deletedOrMatched={}, operator={}, broadcast={}",
                    scope, matchedOrDeleted, operator, broadcast);
        }

        return new ClearResult(
                scope,
                dryRun,
                matchedOrDeleted,
                !dryRun,
                broadcast,
                broadcaster.instanceId(),
                System.currentTimeMillis() - start);
    }

    public ClearResult evictKeys(List<String> keys, boolean dryRun, String operator) {
        if (keys == null || keys.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        List<String> safe = keys.stream().filter(GeoCacheKeys::isGeoDataKey).distinct().toList();
        if (safe.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        long start = System.currentTimeMillis();
        long n = tieredCache.deleteRedisKeysExact(safe, dryRun);
        if (!dryRun) {
            tieredCache.invalidateLocal(safe);
            broadcaster.publish(new CacheInvalidationMessage(
                    broadcaster.instanceId(),
                    CacheInvalidationMessage.SCOPE_KEYS,
                    null, null, null,
                    safe,
                    System.currentTimeMillis()));
            log.info("geo cache keys evicted, count={}, operator={}", n, operator);
        }
        return new ClearResult(
                CacheInvalidationMessage.SCOPE_KEYS,
                dryRun,
                n,
                !dryRun,
                !dryRun && broadcaster.isBroadcastAvailable(),
                broadcaster.instanceId(),
                System.currentTimeMillis() - start);
    }

    private void applyLocalFromBroadcast(CacheInvalidationMessage msg) {
        if (msg == null || !StringUtils.hasText(msg.scope())) {
            return;
        }
        try {
            switch (msg.scope().toUpperCase()) {
                case CacheInvalidationMessage.SCOPE_ALL, CacheInvalidationMessage.SCOPE_COUNTRY ->
                        tieredCache.invalidateLocalAll();
                case CacheInvalidationMessage.SCOPE_REGION, CacheInvalidationMessage.SCOPE_KEYS -> {
                    if (msg.keys() != null && !msg.keys().isEmpty()) {
                        tieredCache.invalidateLocal(msg.keys());
                    } else if (msg.regionId() != null) {
                        tieredCache.invalidateLocal(
                                buildRegionKeys(msg.regionId(), msg.parentId(), msg.countryCode()));
                    }
                }
                default -> log.warn("unknown cache invalidate scope={}", msg.scope());
            }
            log.info("applied remote L1 invalidate, scope={}, from={}", msg.scope(), msg.fromInstanceId());
        } catch (Exception e) {
            log.warn("apply remote L1 invalidate failed: {}", e.getMessage());
        }
    }

    private static List<String> buildRegionKeys(Long regionId, Long parentId, String countryCode) {
        Set<String> keys = new LinkedHashSet<>();
        if (regionId != null && regionId > 0) {
            keys.add(GeoCacheKeys.region(regionId));
            keys.add(GeoCacheKeys.path(regionId));
        }
        if (parentId != null && parentId > 0) {
            keys.add(GeoCacheKeys.children(parentId));
            keys.add(GeoCacheKeys.region(parentId));
        }
        keys.add(GeoCacheKeys.countries(null));
        keys.add(GeoCacheKeys.countries(""));
        if (StringUtils.hasText(countryCode) && countryCode.trim().length() == 2) {
            String cc = countryCode.trim().toUpperCase();
            for (int depth = 1; depth <= 5; depth++) {
                keys.add(GeoCacheKeys.tree(cc, 0L, depth));
                if (regionId != null && regionId > 0) {
                    keys.add(GeoCacheKeys.tree(cc, regionId, depth));
                }
                if (parentId != null && parentId > 0) {
                    keys.add(GeoCacheKeys.tree(cc, parentId, depth));
                }
            }
        }
        return List.copyOf(keys);
    }

    @Schema(description = "地理数据缓存清理请求（按范围清理 Redis L2 与本机/集群 L1）")
    public record ClearRequest(
            @Schema(description = "清理范围（必填，大小写不敏感）：ALL 全部地理数据缓存、COUNTRY 指定国家、REGION 指定区划节点；精确 key 清理请使用 /admin/geo/v1/cache/evict 接口", example = "COUNTRY", requiredMode = Schema.RequiredMode.REQUIRED)
            String scope,
            @Schema(description = "国家 ISO2 代码（scope=COUNTRY 时必填，2 位；scope=REGION 时可选，用于清理该国家下的树缓存）", example = "CN")
            String countryCode,
            @Schema(description = "区划 ID（scope=REGION 时必填，>0；用于清理该区划本身与祖先链缓存，并按 countryCode 清理树缓存）", example = "20006493")
            Long regionId,
            @Schema(description = "父节点 ID（scope=REGION 时可选；用于一并清理其子级列表缓存与父节点自身缓存）", example = "20000001")
            Long parentId,
            @Schema(description = "是否仅预演（可选，默认 false）：true 只统计匹配的缓存数量不删除；false 实际清理并广播失效", example = "false")
            Boolean dryRun
    ) {
    }

    @Schema(description = "地理数据缓存清理结果")
    public record ClearResult(
            @Schema(description = "实际执行的清理范围：ALL、COUNTRY、REGION 或 KEYS（精确 key 清理）", example = "COUNTRY")
            String scope,
            @Schema(description = "是否预演模式：true 表示未实际删除", example = "false")
            boolean dryRun,
            @Schema(description = "Redis 中匹配/删除的 key 数量（dryRun=true 时为匹配或待删除数量；false 时为实际删除数量）", example = "128")
            long deletedRedisKeys,
            @Schema(description = "是否已清理本机 L1 本地缓存（dryRun=true 时为 false）", example = "true")
            boolean localL1Cleared,
            @Schema(description = "是否已向集群广播缓存失效消息（未启用广播或 dryRun=true 时为 false）", example = "true")
            boolean broadcast,
            @Schema(description = "执行清理的实例 ID（用于集群失效广播去重与排障）", example = "geo-7f9c8d-0")
            String instanceId,
            @Schema(description = "本次清理耗时（毫秒）", example = "42")
            long elapsedMs
    ) {
    }
}
