package com.caopan.platform.config;

import org.junit.jupiter.api.Test;
import org.springdoc.core.models.GroupedOpenApi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Swagger UI 分组配置测试（GEO-004 高保）：API 与管理端分文档，顶部下拉切换。
 */
class OpenApiGroupsTest {

    @Test
    void apiAndAdminGroupsConfiguredForSwaggerDropdown() {
        OpenApiConfig config = new OpenApiConfig();
        GroupedOpenApi api = config.apiGroup();
        GroupedOpenApi admin = config.adminGroup();

        assertEquals("api", api.getGroup());
        assertEquals("API 接口", api.getDisplayName());
        assertTrue(api.getPathsToMatch().contains("/api/geo/**"));
        assertTrue(api.getPathsToMatch().contains("/api/platform/v1/auth/**"));

        assertEquals("admin", admin.getGroup());
        assertEquals("Admin 管理接口", admin.getDisplayName());
        assertTrue(admin.getPathsToMatch().contains("/admin/**"));
    }
}
