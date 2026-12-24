package com.caopan.platform.config;

import com.caopan.platform.geo.config.GeoAdminProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.core.env.Environment;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

/**
 * 管理端启动门禁（GEO-004 安全加固）：online/prod 弱密码/弱 legacy secret 必须 fail-fast；本地仅警告。
 */
@ExtendWith(MockitoExtension.class)
class GeoAdminStartupGuardTest {

    @Mock
    private Environment environment;

    private static GeoAdminProperties props(String secret, String bootstrapPassword) {
        return new GeoAdminProperties(true, secret, "/admin", "admin", bootstrapPassword, 7);
    }

    @Test
    void localWeakDefaults_onlyWarn() {
        when(environment.getActiveProfiles()).thenReturn(new String[]{"test"});
        GeoAdminStartupGuard guard = new GeoAdminStartupGuard(environment, props("", "admin"));
        assertDoesNotThrow(() -> guard.run(new DefaultApplicationArguments()));
    }

    @Test
    void online_weakBootstrapPassword_rejects() {
        when(environment.getActiveProfiles()).thenReturn(new String[]{"online"});
        GeoAdminStartupGuard guard = new GeoAdminStartupGuard(environment, props("", "admin"));
        assertThrows(IllegalStateException.class, () -> guard.run(new DefaultApplicationArguments()));
    }

    @Test
    void online_shortBootstrapPassword_rejects() {
        when(environment.getActiveProfiles()).thenReturn(new String[]{"prod"});
        GeoAdminStartupGuard guard = new GeoAdminStartupGuard(environment, props("", "abc123"));
        assertThrows(IllegalStateException.class, () -> guard.run(new DefaultApplicationArguments()));
    }

    @Test
    void online_weakLegacySecret_rejectsEvenWithStrongPassword() {
        when(environment.getActiveProfiles()).thenReturn(new String[]{"online"});
        GeoAdminStartupGuard guard = new GeoAdminStartupGuard(
                environment, props("local-dev-admin-secret", "StrongPass#2026"));
        assertThrows(IllegalStateException.class, () -> guard.run(new DefaultApplicationArguments()));
    }

    @Test
    void online_blankPasswordAndStrongSecret_allows() {
        when(environment.getActiveProfiles()).thenReturn(new String[]{"online"});
        GeoAdminStartupGuard guard = new GeoAdminStartupGuard(
                environment, props("legacy-secret-9f3a", ""));
        // 未配置 bootstrap 密码 → 不种子管理员（由运维创建/环境变量注入）；显式非弱 secret 允许
        assertDoesNotThrow(() -> guard.run(new DefaultApplicationArguments()));
    }

    @Test
    void online_strongPassword_allows() {
        when(environment.getActiveProfiles()).thenReturn(new String[]{"online"});
        GeoAdminStartupGuard guard = new GeoAdminStartupGuard(
                environment, props("", "StrongPass#2026"));
        assertDoesNotThrow(() -> guard.run(new DefaultApplicationArguments()));
    }
}
