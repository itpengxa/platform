package com.caopan.platform.geo.cache;

import com.caopan.platform.geo.config.runtime.EffectiveCacheSettings;
import com.caopan.platform.geo.metrics.GeoMetrics;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

/**
 * 三级缓存实现（GEO-001 / platform-geo-service）。
 * <p>读路径：Caffeine (L1) → Redis (L2) → DB Loader (L3)。
 * L1/L2 可通过运行时配置热开关（容灾 / 控内存）；L3 对同一 key 做 singleflight 防击穿。</p>
 */
public class TieredCache {

    private static final Logger log = LoggerFactory.getLogger(TieredCache.class);

    /** L1 负缓存哨兵（表示 DB 明确无数据）；L1 对该值使用短 TTL（与 L2 负缓存对齐） */
    public static final Object NULL_SENTINEL = new Object();
    private static final String REDIS_NULL = "__NULL__";

    private final Cache<String, Object> localCache;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    /** Redis 客户端是否可用（与运行时开关无关） */
    private final boolean redisAvailable;
    private final Duration negativeTtl;
    private final EffectiveCacheSettings settings;
    private final ConcurrentHashMap<String, CompletableFuture<Object>> inflight = new ConcurrentHashMap<>();
    /** 可观测性指标；不会为 null（测试默认 no-op） */
    private volatile GeoMetrics metrics = GeoMetrics.noop();

    /** 装配指标（bootstrap CacheConfig 调用；单测/无 registry 场景可省略）。 */
    public void setMetrics(GeoMetrics metrics) {
        this.metrics = metrics == null ? GeoMetrics.noop() : metrics;
    }

    /**
     * 测试/兼容构造：无运行时开关时，redisEnabled 同时表示 L2 是否开启。
     */
    public TieredCache(Cache<String, Object> localCache,
                       StringRedisTemplate redisTemplate,
                       ObjectMapper objectMapper,
                       boolean redisEnabled,
                       Duration negativeTtl) {
        this(localCache, redisTemplate, objectMapper, redisEnabled, negativeTtl, null);
    }

    /**
     * 注入依赖构造。
     *
     * @param localCache     L1 Caffeine
     * @param redisTemplate  L2 Redis，可为 null
     * @param objectMapper   JSON 序列化
     * @param redisAvailable Redis 客户端是否可用
     * @param negativeTtl    负缓存 TTL
     * @param settings       运行时 L1/L2 开关；null 时 L1 恒开、L2 跟随 redisAvailable
     */
    public TieredCache(Cache<String, Object> localCache,
                       StringRedisTemplate redisTemplate,
                       ObjectMapper objectMapper,
                       boolean redisAvailable,
                       Duration negativeTtl,
                       EffectiveCacheSettings settings) {
        this.localCache = localCache;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.redisAvailable = redisAvailable && redisTemplate != null;
        this.negativeTtl = negativeTtl == null || negativeTtl.isZero() || negativeTtl.isNegative()
                ? Duration.ofSeconds(30)
                : negativeTtl;
        this.settings = settings;
    }

    /** 运行时是否启用本地 L1。 */
    public boolean localEnabled() {
        return settings == null || settings.l1Enabled();
    }

    /** 运行时是否启用 Redis L2。 */
    public boolean redisEnabled() {
        return redisAvailable && (settings == null || settings.redisEnabled());
    }

    /**
     * 三级读取：L1 → L2 → L3(dbLoader)；命中后按层回填。
     */
    @SuppressWarnings("unchecked")
    public <T> T get(String key, TypeReference<T> type, Duration l2Ttl, Supplier<T> dbLoader) {
        if (localEnabled()) {
            Object local = localCache.getIfPresent(key);
            if (local != null) {
                if (local == NULL_SENTINEL) {
                    log.debug("L1 negative hit, key={}", key);
                    metrics.cacheRequest("l1", "negative");
                    return null;
                }
                log.debug("L1 hit, key={}", key);
                metrics.cacheRequest("l1", "hit");
                return cast(local, type);
            }
        }
        metrics.cacheRequest("l1", "miss");

        RedisGet<T> redisGet = getFromRedis(key, type);
        if (redisGet.hit) {
            if (redisGet.negative) {
                log.debug("L2 negative hit, key={}", key);
                metrics.cacheRequest("l2", "negative");
                putLocalNegative(key);
                return null;
            }
            log.debug("L2 hit, key={}", key);
            metrics.cacheRequest("l2", "hit");
            asyncPutLocal(key, redisGet.value);
            return redisGet.value;
        }
        if (redisEnabled()) {
            metrics.cacheRequest("l2", "miss");
        }

        CompletableFuture<Object> created = new CompletableFuture<>();
        CompletableFuture<Object> existing = inflight.putIfAbsent(key, created);
        if (existing != null) {
            log.debug("L3 singleflight wait, key={}", key);
            metrics.cacheRequest("l3", "singleflight");
            try {
                Object joined = existing.join();
                if (joined == NULL_SENTINEL) {
                    return null;
                }
                return cast(joined, type);
            } catch (CompletionException ex) {
                Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                if (cause instanceof RuntimeException runtimeException) {
                    throw runtimeException;
                }
                throw new IllegalStateException(cause);
            }
        }

        try {
            log.debug("L3 load, key={}", key);
            metrics.cacheRequest("l3", "load");
            T fromDb = dbLoader.get();
            if (fromDb != null) {
                putRedis(key, fromDb, l2Ttl);
                asyncPutLocal(key, fromDb);
                created.complete(fromDb);
            } else {
                metrics.cacheRequest("l3", "negative");
                putNegative(key);
                created.complete(NULL_SENTINEL);
            }
            return fromDb;
        } catch (Throwable t) {
            metrics.cacheRequest("l3", "error");
            created.completeExceptionally(t);
            if (t instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException(t);
        } finally {
            inflight.remove(key, created);
        }
    }

    /**
     * 主动写入 L1+L2（value 为 null 时改写负缓存）。
     */
    public void put(String key, Object value, Duration l2Ttl) {
        if (value == null) {
            putNegative(key);
            return;
        }
        putRedis(key, value, l2Ttl);
        putLocal(key, value);
    }

    /**
     * 写入负缓存（L1 哨兵 + L2 {@code __NULL__}）。
     */
    public void putNegative(String key) {
        putLocalNegative(key);
        if (!redisEnabled()) {
            return;
        }
        try {
            redisTemplate.opsForValue().set(key, REDIS_NULL, negativeTtl);
        } catch (Exception e) {
            log.warn("L2 negative put failed, key={}, err={}", key, e.toString());
        }
    }

    private void putLocal(String key, Object value) {
        if (!localEnabled() || key == null || value == null) {
            return;
        }
        localCache.put(key, value);
    }

    private void putLocalNegative(String key) {
        if (!localEnabled() || key == null) {
            return;
        }
        localCache.put(key, NULL_SENTINEL);
    }

    /**
     * 同时失效 L1 与 L2。
     *
     * @param key 缓存键
     */
    public void evict(String key) {
        invalidateLocal(key);
        deleteRedisKey(key);
    }

    /** 仅失效本机 L1。 */
    public void invalidateLocal(String key) {
        if (key != null) {
            localCache.invalidate(key);
        }
    }

    /** 批量仅失效本机 L1。 */
    public void invalidateLocal(Collection<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return;
        }
        localCache.invalidateAll(keys);
    }

    /** 清空本机 L1（本 Bean 仅承载 geo 数据缓存）。 */
    public void invalidateLocalAll() {
        localCache.invalidateAll();
    }

    public long localEstimatedSize() {
        return localCache.estimatedSize();
    }

    /**
     * 管理端只读探查：不回源 DB，返回 L1/L2 是否命中及内容。
     */
    public Map<String, Object> inspect(String key) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("l1Enabled", localEnabled());
        m.put("l2Enabled", redisEnabled());

        if (localEnabled()) {
            Object local = localCache.getIfPresent(key);
            if (local == null) {
                m.put("l1Present", false);
                m.put("l1Negative", false);
                m.put("l1Value", null);
            } else if (local == NULL_SENTINEL) {
                m.put("l1Present", true);
                m.put("l1Negative", true);
                m.put("l1Value", null);
            } else {
                m.put("l1Present", true);
                m.put("l1Negative", false);
                m.put("l1Value", toInspectValue(local));
            }
        } else {
            m.put("l1Present", false);
            m.put("l1Negative", false);
            m.put("l1Value", null);
        }

        if (!redisEnabled()) {
            m.put("l2Present", false);
            m.put("l2Negative", false);
            m.put("l2Raw", null);
            m.put("l2Value", null);
            fillFoundSourceValue(m);
            return m;
        }
        try {
            String raw = redisTemplate.opsForValue().get(key);
            if (raw == null || raw.isEmpty()) {
                m.put("l2Present", false);
                m.put("l2Negative", false);
                m.put("l2Raw", null);
                m.put("l2Value", null);
            } else if (REDIS_NULL.equals(raw)) {
                m.put("l2Present", true);
                m.put("l2Negative", true);
                m.put("l2Raw", raw);
                m.put("l2Value", null);
            } else {
                m.put("l2Present", true);
                m.put("l2Negative", false);
                m.put("l2Raw", raw.length() > 200_000 ? raw.substring(0, 200_000) + "...(truncated)" : raw);
                m.put("l2Value", parseJsonLoose(raw));
            }
        } catch (Exception e) {
            m.put("l2Present", false);
            m.put("l2Error", e.toString());
            m.put("l2Negative", false);
            m.put("l2Raw", null);
            m.put("l2Value", null);
        }
        fillFoundSourceValue(m);
        return m;
    }

    private static void fillFoundSourceValue(Map<String, Object> m) {
        boolean found = Boolean.TRUE.equals(m.get("l1Present")) || Boolean.TRUE.equals(m.get("l2Present"));
        m.put("found", found);
        Object value = null;
        String source = null;
        if (Boolean.TRUE.equals(m.get("l1Present")) && !Boolean.TRUE.equals(m.get("l1Negative"))) {
            value = m.get("l1Value");
            source = "L1";
        } else if (Boolean.TRUE.equals(m.get("l2Present")) && !Boolean.TRUE.equals(m.get("l2Negative"))) {
            value = m.get("l2Value");
            source = "L2";
        } else if (found) {
            source = "NEGATIVE";
        }
        m.put("value", value);
        m.put("source", source);
    }

    private Object toInspectValue(Object local) {
        try {
            return objectMapper.convertValue(local, Object.class);
        } catch (Exception e) {
            return String.valueOf(local);
        }
    }

    private Object parseJsonLoose(String raw) {
        try {
            return objectMapper.readValue(raw, Object.class);
        } catch (Exception e) {
            return raw;
        }
    }

    /**
     * 按 Redis SCAN 模式删除 L2 键；不触碰 L1。
     *
     * @param patterns Redis MATCH 模式列表
     * @param dryRun   true 只计数不删除
     * @return 匹配（或已删除）键数量
     */
    public long clearRedisByPatterns(Collection<String> patterns, boolean dryRun) {
        if (!redisEnabled() || patterns == null || patterns.isEmpty()) {
            return 0L;
        }
        Set<String> matched = scanRedisKeys(patterns);
        if (dryRun || matched.isEmpty()) {
            return matched.size();
        }
        return deleteRedisKeys(matched);
    }

    /**
     * SCAN 匹配键（排除 rl）；供 dryRun / 清理复用。
     */
    public Set<String> scanRedisKeys(Collection<String> patterns) {
        Set<String> matched = new HashSet<>();
        if (!redisEnabled() || patterns == null) {
            return matched;
        }
        for (String pattern : patterns) {
            if (pattern == null || pattern.isBlank()) {
                continue;
            }
            try {
                ScanOptions options = ScanOptions.scanOptions().match(pattern).count(200).build();
                try (Cursor<String> cursor = redisTemplate.scan(options)) {
                    while (cursor.hasNext()) {
                        matched.add(cursor.next());
                    }
                }
            } catch (Exception e) {
                log.warn("L2 scan failed, pattern={}, err={}", pattern, e.toString());
            }
        }
        matched.removeIf(k -> k == null || k.startsWith(GeoCacheKeys.PREFIX + "rl:") || !GeoCacheKeys.isGeoDataKey(k));
        return matched;
    }

    /**
     * 精确删除 L2 键列表；跳过非 geo 数据键与 rl。
     */
    public long deleteRedisKeysExact(Collection<String> keys, boolean dryRun) {
        if (!redisEnabled() || keys == null || keys.isEmpty()) {
            return 0L;
        }
        List<String> safe = new ArrayList<>();
        for (String key : keys) {
            if (GeoCacheKeys.isGeoDataKey(key)) {
                safe.add(key);
            }
        }
        if (dryRun || safe.isEmpty()) {
            return safe.size();
        }
        return deleteRedisKeys(safe);
    }

    private void deleteRedisKey(String key) {
        if (!redisEnabled() || key == null) {
            return;
        }
        try {
            redisTemplate.delete(key);
        } catch (Exception e) {
            log.warn("L2 evict failed, key={}, err={}", key, e.toString());
        }
    }

    private long deleteRedisKeys(Collection<String> keys) {
        if (!redisEnabled() || keys == null || keys.isEmpty()) {
            return 0L;
        }
        try {
            Long n = redisTemplate.delete(keys);
            return n == null ? 0L : n;
        } catch (Exception e) {
            log.warn("L2 batch delete failed, size={}, err={}", keys.size(), e.toString());
            long deleted = 0L;
            for (String key : keys) {
                try {
                    Boolean ok = redisTemplate.delete(key);
                    if (Boolean.TRUE.equals(ok)) {
                        deleted++;
                    }
                } catch (Exception ignored) {
                    // continue
                }
            }
            return deleted;
        }
    }

    private static final class RedisGet<T> {
        final boolean hit;
        final boolean negative;
        final T value;

        RedisGet(boolean hit, boolean negative, T value) {
            this.hit = hit;
            this.negative = negative;
            this.value = value;
        }
    }

    private <T> RedisGet<T> getFromRedis(String key, TypeReference<T> type) {
        if (!redisEnabled()) {
            return new RedisGet<>(false, false, null);
        }
        try {
            String json = redisTemplate.opsForValue().get(key);
            if (json == null || json.isEmpty()) {
                return new RedisGet<>(false, false, null);
            }
            if (REDIS_NULL.equals(json)) {
                return new RedisGet<>(true, true, null);
            }
            return new RedisGet<>(true, false, objectMapper.readValue(json, type));
        } catch (Exception e) {
            log.warn("L2 get failed, degrade to DB, key={}, err={}", key, e.toString());
            return new RedisGet<>(false, false, null);
        }
    }

    private void putRedis(String key, Object value, Duration ttl) {
        if (!redisEnabled()) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(value);
            Duration useTtl = ttl == null || ttl.isZero() || ttl.isNegative()
                    ? Duration.ofHours(1)
                    : ttl;
            redisTemplate.opsForValue().set(key, json, useTtl);
        } catch (Exception e) {
            log.warn("L2 put failed, key={}, err={}", key, e.toString());
        }
    }

    private void asyncPutLocal(String key, Object value) {
        if (!localEnabled()) {
            return;
        }
        Thread.startVirtualThread(() -> {
            try {
                if (!localEnabled()) {
                    return;
                }
                localCache.put(key, value);
                log.debug("L1 async warm done, key={}", key);
            } catch (Exception e) {
                log.warn("L1 async warm failed, key={}, err={}", key, e.toString());
            }
        });
    }

    @SuppressWarnings("unchecked")
    private <T> T cast(Object value, TypeReference<T> type) {
        if (value == null || value == NULL_SENTINEL) {
            return null;
        }
        try {
            return (T) value;
        } catch (ClassCastException e) {
            return objectMapper.convertValue(value, type);
        }
    }
}
