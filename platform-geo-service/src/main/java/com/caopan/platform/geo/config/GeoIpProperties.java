package com.caopan.platform.geo.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * IP 定位供应商配置（GEO-004 高保功能）。
 * <p>默认使用 ipinfo（HTTPS、无需 key 可低量调用）；也可切换 ip-api（HTTP 免费接口）或自建代理
 * （通过 base-url 指向兼容网关）。生产建议配置自有 key/商业 SLA，并遵守供应商条款。</p>
 */
@ConfigurationProperties(prefix = "platform.geo.ip")
public record GeoIpProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("ip-api") String provider,
        @DefaultValue("http://ip-api.com/json/") String baseUrl,
        @DefaultValue("3000") int timeoutMs,
        @DefaultValue("") String apiKey,
        @DefaultValue("platform-geo/1.0") String userAgent,
        @DefaultValue("true") boolean fallbackEnabled
) {
    public String normalizedProvider() {
        String p = provider == null ? "ip-api" : provider.trim().toLowerCase();
        if (p.isEmpty()) {
            return "ip-api";
        }
        return ("ipapi".equals(p)) ? "ip-api" : p;
    }

    public String alternateProvider() {
        String p = normalizedProvider();
        if ("ip-api".equals(p)) {
            return "ipinfo";
        }
        if ("ipinfo".equals(p)) {
            return "ip-api";
        }
        return null;
    }

    public String baseUrlFor(String providerName) {
        if (providerName != null && providerName.equals(normalizedProvider())) {
            return normalizedBaseUrl();
        }
        return "ipinfo".equals(providerName) ? "https://ipinfo.io/" : "http://ip-api.com/json/";
    }

    public String normalizedBaseUrl() {
        String b = baseUrl == null ? "" : baseUrl.trim();
        if (b.isEmpty()) {
            return "ipinfo".equals(normalizedProvider()) ? "https://ipinfo.io/" : "http://ip-api.com/json/";
        }
        return b.endsWith("/") ? b : b + "/";
    }

    public int effectiveTimeoutMs() {
        return timeoutMs <= 0 ? 3000 : Math.min(timeoutMs, 15000);
    }
}
