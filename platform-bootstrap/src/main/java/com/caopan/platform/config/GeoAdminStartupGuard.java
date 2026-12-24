package com.caopan.platform.config;

import com.caopan.platform.geo.config.GeoAdminProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 管理端启动门禁（GEO-002 / GEO-004 加固）。
 * <p>管理鉴权以账号密码登录为准；online/prod 使用弱默认 bootstrap-password 或弱 legacy admin-secret
 * 时直接拒绝启动（fail-fast）；本地 test/dev 仅警告。</p>
 */
@Component
public class GeoAdminStartupGuard implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(GeoAdminStartupGuard.class);

    private final Environment environment;
    private final GeoAdminProperties adminProperties;

    public GeoAdminStartupGuard(Environment environment, GeoAdminProperties adminProperties) {
        this.environment = environment;
        this.adminProperties = adminProperties;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!adminProperties.enabled()) {
            log.warn("platform.geo.admin.enabled=false — 管理端未启用");
            return;
        }
        log.info("geo admin auth mode: username/password session (X-Admin-Token)");
        boolean onlineLike = isOnlineLike();
        String secret = adminProperties.normalizedSecret();
        if (StringUtils.hasText(secret)) {
            if (isWeakAdminSecret(secret)) {
                if (onlineLike) {
                    throw new IllegalStateException(
                            "online/prod 禁止配置弱默认 platform.geo.admin.secret，请清空并仅使用管理员登录（X-Admin-Token）");
                }
                log.warn("platform.geo.admin.secret 为弱默认值，建议清空并仅使用管理员登录");
            } else {
                log.info("legacy X-Admin-Secret still accepted for compatibility");
            }
        }
        String bp = adminProperties.bootstrapPassword();
        if (StringUtils.hasText(bp) && isWeakPassword(bp)) {
            if (onlineLike) {
                throw new IllegalStateException(
                        "online/prod 禁止使用弱默认 bootstrap admin 密码，请通过 PLATFORM_ADMIN_BOOTSTRAP_PASSWORD 注入 ≥8 位强密码");
            }
            log.warn("bootstrap admin password is weak — local only, change after first login");
        } else if (!StringUtils.hasText(bp)) {
            log.info("bootstrap admin password blank — 不会自动种子管理员（已有库请确保已创建）");
        }
    }

    private boolean isOnlineLike() {
        String[] profiles = environment.getActiveProfiles();
        if (profiles == null) {
            return false;
        }
        for (String p : profiles) {
            if ("online".equalsIgnoreCase(p) || "prod".equalsIgnoreCase(p)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isWeakAdminSecret(String secret) {
        if (!StringUtils.hasText(secret)) {
            return true;
        }
        String s = secret.trim().toLowerCase();
        return "local-dev-admin-secret".equals(s)
                || "changeme".equals(s)
                || "secret".equals(s)
                || "password".equals(s);
    }

    private static boolean isWeakPassword(String password) {
        if (password == null) {
            return true;
        }
        String s = password.trim().toLowerCase();
        return s.length() < 8
                || "admin".equals(s)
                || "admin123".equals(s)
                || "password".equals(s)
                || "changeme".equals(s)
                || "12345678".equals(s)
                || "platform".equals(s);
    }
}
