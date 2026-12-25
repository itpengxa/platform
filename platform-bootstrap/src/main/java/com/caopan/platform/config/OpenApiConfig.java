package com.caopan.platform.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI 元信息（GEO-004）。仅当 springdoc.api-docs.enabled=true 时装配；online 默认关闭。
 * 运行期：聚合 /v3/api-docs（全部 51 paths）、分组 /v3/api-docs/api（用户侧 API 10 paths）、
 * /v3/api-docs/admin（管理端 41 paths）；Swagger UI 顶部下拉「Select a definition」切换 API/Admin，
 * 配置见 application.yml 的 springdoc.swagger-ui.urls。仓库快照：docs/geo/openapi.json / openapi.yaml。
 */
@Configuration
@ConditionalOnProperty(name = "springdoc.api-docs.enabled", havingValue = "true", matchIfMissing = true)
public class OpenApiConfig {

    @Bean
    public OpenAPI geoOpenApi() {
        return new OpenAPI().info(new Info()
                .title("Platform GEO API")
                .version("1.0.0")
                .description("全球行政区划 / 邮政编码 / 经纬度反查 / 缺省上报与管理端接口。"
                        + "用户侧 /api/geo/v1/** 走 Token 鉴权（test 可关）与 IP 限流；"
                        + "管理端 /admin/** 走管理员会话（X-Admin-Token）或兼容 X-Admin-Secret。")
                .description("用户侧 API：/api/geo/v1/** 与 /api/platform/v1/auth/**；"
                        + "管理端：/admin/**。Swagger UI 顶部下拉可切换「API 接口 / Admin 管理接口」。"));
    }

    /**
     * 用户侧 API 分组（Swagger UI：「API 接口」）：区划/邮编/反查/IP/缺省上报 + Token 签发。
     * 聚合文档 /v3/api-docs 仍保留全部路径，供旧调用方/文档快照兼容。
     */
    @Bean
    public GroupedOpenApi apiGroup() {
        return GroupedOpenApi.builder()
                .group("api")
                .displayName("API 接口")
                .pathsToMatch("/api/geo/**", "/api/platform/v1/auth/**")
                .build();
    }

    /**
     * 管理端分组（Swagger UI：「Admin 管理接口」）：/admin/geo/** 与 /admin/platform/**。
     */
    @Bean
    public GroupedOpenApi adminGroup() {
        return GroupedOpenApi.builder()
                .group("admin")
                .displayName("Admin 管理接口")
                .pathsToMatch("/admin/**")
                .build();
    }
}
