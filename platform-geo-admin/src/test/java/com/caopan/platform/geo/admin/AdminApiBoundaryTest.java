package com.caopan.platform.geo.admin;

import com.caopan.platform.api.annotation.GeoApi;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RequestMapping;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 管理端 Web 模块边界测试（GEO-004）：管理端 Controller 不得标注用户侧 @GeoApi，
 * 且全部挂在 /admin 路径下，避免误入 GeoAccessAspect 或用户侧限流。
 */
class AdminApiBoundaryTest {

    private static final Class<?>[] ADMIN_CONTROLLERS = {
            AccessClientAdminController.class, AccessTokenAdminController.class,
            AdminAuthController.class, AdminUserAdminController.class,
            GeoCacheAdminController.class, GeoRegionAdminController.class,
            GeoRegionL5AdminController.class, GeoReportAdminController.class,
            OperationLogAdminController.class, RuntimeConfigAdminController.class,
            StatsAdminController.class
    };

    @Test
    void adminControllersAreNotGeoApiAndMountedUnderAdminPrefix() {
        for (Class<?> c : ADMIN_CONTROLLERS) {
            assertNull(c.getAnnotation(GeoApi.class), c.getSimpleName() + " 不应标注 @GeoApi");
            RequestMapping rm = c.getAnnotation(RequestMapping.class);
            assertNotNull(rm, c.getSimpleName() + " 缺少 @RequestMapping");
            assertTrue(rm.value().length > 0, c.getSimpleName() + " 路径为空");
            assertTrue(rm.value()[0].startsWith("/admin/"), c.getSimpleName() + " 路径应为 /admin/："
                    + rm.value()[0]);
        }
    }
}
