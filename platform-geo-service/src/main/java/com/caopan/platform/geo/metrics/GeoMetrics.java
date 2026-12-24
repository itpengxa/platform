package com.caopan.platform.geo.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * GEO 可观测性指标（GEO-004）：缓存分层命中/回源、限流、反查来源、API 请求与耗时。
 * <p>依赖 Micrometer；当运行环境无 {@link MeterRegistry}（如纯单测直接 new 服务对象）时自动降级为空操作。
 * 标签均控制在低基数（分层/桶/来源/Controller 简名），避免时序基数爆炸。</p>
 */
@Component
public class GeoMetrics {

    private static final GeoMetrics NOOP = new GeoMetrics((MeterRegistry) null);

    private final MeterRegistry registry;

    @Autowired
    public GeoMetrics(ObjectProvider<MeterRegistry> registryProvider) {
        this(registryProvider == null ? null : registryProvider.getIfAvailable());
    }

    private GeoMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /** 无指标环境（单测/非 Spring 场景）的空操作实例。 */
    public static GeoMetrics noop() {
        return NOOP;
    }

    /**
     * 缓存请求计数。
     *
     * @param layer  l1 / l2 / l3
     * @param result hit / negative / miss / load / error / singleflight
     */
    public void cacheRequest(String layer, String result) {
        if (registry == null) {
            return;
        }
        Counter.builder("geo.cache.requests")
                .description("GEO cache requests by layer/result")
                .tag("layer", layer)
                .tag("result", result)
                .register(registry)
                .increment();
    }

    /**
     * 限流请求计数。
     *
     * @param bucket  default / tree / search / issue
     * @param allowed true 放行，false 拒绝（429）
     */
    public void rateLimit(String bucket, boolean allowed) {
        if (registry == null) {
            return;
        }
        Counter.builder("geo.rate_limit.requests")
                .description("GEO IP rate limit requests by bucket/result")
                .tag("bucket", bucket)
                .tag("result", allowed ? "allowed" : "rejected")
                .register(registry)
                .increment();
    }

    /**
     * 经纬度反查来源计数。
     *
     * @param source local / nominatim / none
     */
    public void reverseSource(String source) {
        if (registry == null) {
            return;
        }
        Counter.builder("geo.reverse.requests")
                .description("Reverse geocode answers by source")
                .tag("source", source)
                .register(registry)
                .increment();
    }

    /**
     * 用户侧 GEO API 计数与耗时。
     *
     * @param controller Controller 简名（低基数）
     * @param success    是否成功
     * @param costNs     耗时（纳秒）
     */
    public void apiRequest(String controller, boolean success, long costNs) {
        if (registry == null) {
            return;
        }
        String c = controller == null ? "unknown" : controller;
        String result = success ? "success" : "error";
        Counter.builder("geo.api.requests")
                .description("GEO user API requests by controller/result")
                .tag("controller", c)
                .tag("result", result)
                .register(registry)
                .increment();
        Timer.builder("geo.api.duration")
                .description("GEO user API duration by controller/result")
                .tag("controller", c)
                .tag("result", result)
                .register(registry)
                .record(Math.max(costNs, 0L), TimeUnit.NANOSECONDS);
    }
}
