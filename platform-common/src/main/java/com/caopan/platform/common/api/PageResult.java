package com.caopan.platform.common.api;

import io.swagger.v3.oas.annotations.media.Schema;

import java.io.Serial;
import java.io.Serializable;
import java.util.Collections;
import java.util.List;

/**
 * 分页结果（GEO-002 管理端通用）。
 */
@Schema(description = "分页结果（管理端通用分页包装）：total 总记录数、pageNum 当前页码（从 1 开始）、pageSize 每页条数、"
        + "list 当前页数据（非 null，空页为空数组）")
public record PageResult<T>(
        @Schema(description = "总记录数（满足条件的全部记录数，非当前页条数）", example = "128",
                requiredMode = Schema.RequiredMode.REQUIRED) long total,
        @Schema(description = "当前页码（从 1 开始）", example = "1",
                requiredMode = Schema.RequiredMode.REQUIRED) int pageNum,
        @Schema(description = "每页条数（调用方传入，通常 1~100）", example = "20",
                requiredMode = Schema.RequiredMode.REQUIRED) int pageSize,
        @Schema(description = "当前页数据列表（非 null；无数据或入参为 null 时为空数组 []）",
                requiredMode = Schema.RequiredMode.REQUIRED) List<T> list) implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    public static <T> PageResult<T> of(long total, int pageNum, int pageSize, List<T> list) {
        return new PageResult<>(total, pageNum, pageSize, list == null ? Collections.emptyList() : list);
    }

    public long getTotal() {
        return total;
    }

    public int getPageNum() {
        return pageNum;
    }

    public int getPageSize() {
        return pageSize;
    }

    public List<T> getList() {
        return list;
    }
}
