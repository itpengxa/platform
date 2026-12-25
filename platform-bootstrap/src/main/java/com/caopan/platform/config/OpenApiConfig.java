package com.caopan.platform.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Schema;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;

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
                .description("全球行政区划 / 邮政编码 / 经纬度反查 / IP 定位 / 缺省上报与管理端接口文档。\n\n"
                        + "- **用户侧 API**：`/api/geo/v1/**`（区划、邮编、反查、IP 定位、缺省上报）与 "
                        + "`/api/platform/v1/auth/token/issue`（令牌签发）；Token 鉴权（test 可关）+ IP 限流。\n"
                        + "- **管理端 API**：`/admin/**`（管理员登录、区划/街道维护、接入方与令牌、缓存、运行配置、统计、上报审核、操作日志）；"
                        + "需管理员会话 `X-Admin-Token`（兼容 `X-Admin-Secret`）。\n"
                        + "- **统一响应**：`Result{code, message, data}`，`code=0` 成功、非 0 为业务错误码；分页数据为 `PageResult{total, pageNum, pageSize, list}`。\n"
                        + "- **Swagger 分组**：页面顶部「Select a definition」下拉可切换 **API 接口（10 paths）** / **Admin 管理接口（41 paths）**，"
                        + "聚合文档 `/v3/api-docs` 保留全部 51 paths。每个接口均有中文摘要/说明/参数说明，每个 Schema 字段均有中文说明与示例。")
                .contact(new io.swagger.v3.oas.models.info.Contact()
                        .name("Platform GEO Team")
                        .url("https://github.com/itpengxa/platform")));
    }

    /**
     * 泛型包装（Result&lt;T&gt;/PageResult&lt;T&gt;）在 springdoc 按具体 T 展开为 ResultXxx/PageResultXxx 时，
     * 会把 data 属性替换为 $ref 而丢失 @Schema 字段说明；此处统一补齐 data/list 字段说明与包装类说明，
     * 保证「Schemas」与响应示例里泛型字段也有中文说明。对聚合/分组文档均生效。
     */
    @Bean
    public OpenApiCustomizer resultWrapperSchemaCustomizer() {
        return OpenApiConfig::fillResultWrapperDescriptions;
    }

    static void fillResultWrapperDescriptions(OpenAPI openApi) {
        if (openApi == null || openApi.getComponents() == null || openApi.getComponents().getSchemas() == null) {
            return;
        }
        Map<String, Schema> schemas = openApi.getComponents().getSchemas();
        for (Map.Entry<String, Schema> e : schemas.entrySet()) {
            String name = e.getKey();
            Schema<?> schema = e.getValue();
            if (schema == null) {
                continue;
            }
            if (name.startsWith("Result")) {
                if (schema.getDescription() == null || schema.getDescription().isBlank()) {
                    schema.setDescription("统一 API 响应体：code=0 表示成功、非 0 为业务错误码；data 为业务数据（失败时为 null）");
                }
                fillProperty(schema, "data",
                        "业务数据：成功时为对应接口的响应对象/列表/分页等；失败时为 null（具体结构见 data 引用的 Schema）");
            } else if (name.startsWith("PageResult")) {
                if (schema.getDescription() == null || schema.getDescription().isBlank()) {
                    schema.setDescription("分页结果：total 总记录数、pageNum 当前页码（从 1 开始）、pageSize 每页条数、list 当前页数据");
                }
                fillProperty(schema, "list",
                        "当前页数据列表（非 null；无数据或入参为 null 时为空数组 []）");
            }
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void fillProperty(Schema<?> schema, String field, String description) {
        Map<String, Schema> props = schema.getProperties();
        if (props == null || !props.containsKey(field)) {
            return;
        }
        Schema prop = props.get(field);
        if (prop == null) {
            return;
        }
        String desc = (prop.getDescription() == null || prop.getDescription().isBlank())
                ? description : prop.getDescription();
        String ref = prop.get$ref();
        if (ref != null && !ref.isBlank()) {
            // swagger-core 的 SchemaSerializer 对裸 $ref 只输出 {"$ref": ...}，会丢弃 description；
            // 泛型 data 展开为 $ref 时改用 allOf: [$ref] + description，Swagger UI 可同时展示说明与模型链接。
            Schema wrapper = new Schema();
            wrapper.setDescription(desc);
            wrapper.addAllOfItem(new Schema().$ref(ref));
            props.put(field, wrapper);
        } else if (prop.getDescription() == null || prop.getDescription().isBlank()) {
            prop.setDescription(desc);
        }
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
                .addOpenApiCustomizer(OpenApiConfig::fillResultWrapperDescriptions)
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
                .addOpenApiCustomizer(OpenApiConfig::fillResultWrapperDescriptions)
                .build();
    }
}
