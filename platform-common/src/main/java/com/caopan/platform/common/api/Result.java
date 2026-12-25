package com.caopan.platform.common.api;

import io.swagger.v3.oas.annotations.media.Schema;

import java.io.Serial;
import java.io.Serializable;

/**
 * 统一 API 响应体（JDK21 record，不可变）。
 */
@Schema(description = "统一 API 响应体：code=0 表示成功、非 0 为业务错误码；data 为业务数据（失败时为 null）；"
        + "业务错误通常仍返回 HTTP 200 + Result.code，未授权返回 HTTP 401，限流返回 HTTP 429")
public record Result<T>(
        @Schema(description = "业务状态码：0=成功；非 0 为业务错误码（如 40000 参数非法、40003 区划不存在、40004 IP 非法、"
                + "40029 限流、40100 未授权、50000 系统异常）；业务错误通常返回 HTTP 200 + Result.code，未授权返回 HTTP 401，"
                + "限流返回 HTTP 429，未映射路径返回 HTTP 404（40404）", example = "0",
                requiredMode = Schema.RequiredMode.REQUIRED) int code,
        @Schema(description = "提示信息：成功默认 \"success\"；失败为对应错误文案（英文，如 Invalid parameter / Region not found）",
                example = "success", requiredMode = Schema.RequiredMode.REQUIRED) String message,
        @Schema(description = "业务数据：成功时为对应接口的响应对象/列表/分页等；失败时为 null") T data) implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    public static <T> Result<T> ok(T data) {
        return new Result<>(0, "success", data);
    }

    public static <T> Result<T> fail(int code, String message) {
        return new Result<>(code, message, null);
    }

    /** Jackson / 旧调用兼容 */
    public int getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    /** 业务数据；运行期 OpenAPI 泛型包装（ResultXxx）中 data 属性由该注解补充字段说明。 */
    @Schema(description = "业务数据：成功时为对应接口的响应对象/列表/分页等；失败时为 null")
    public T getData() {
        return data;
    }
}
