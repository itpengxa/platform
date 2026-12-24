package com.caopan.platform.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI 元信息（GEO-004）。仅当 springdoc.api-docs.enabled=true 时装配；online 默认关闭。
 * 运行期：/v3/api-docs（JSON）、/swagger-ui.html；仓库快照：docs/geo/openapi.json / openapi.yaml。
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
                        + "管理端 /admin/** 走管理员会话（X-Admin-Token）或兼容 X-Admin-Secret。"));
    }
}
