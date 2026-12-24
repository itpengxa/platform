package com.caopan.platform.api.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 用户侧 GEO 开放 API 标记（GEO-004 契约/边界加固）。
 * <p>标注在 {@code /api/geo/v1/**} 用户 Controller 类型上；{@code GeoAccessAspect} 仅对带此注解的
 * Controller 执行 DB Token 鉴权、入参/异常日志与调用统计，避免新增 Controller 因换包名而静默绕过鉴权。
 * 管理端 Controller 不走本切面，使用 {@code AdminAuthFilter} 会话鉴权。</p>
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface GeoApi {
}
