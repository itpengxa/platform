package com.caopan.platform.api.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 区划搜索结果视图对象（GEO-001）。
 * <p>在 {@link RegionVO} 基础上增加 fullPathName：按 lang 拼接祖先链展示名，
 * 供搜索结果展示「国家/省/市/…」完整路径。search 强制国家 + 前缀匹配。</p>
 */
@Schema(description = "区划搜索结果视图（GEO-001）：在 RegionVO 基础上增加 fullPathName（祖先链 displayName 用 / 拼接），"
        + "供搜索结果展示国家/省/市/…完整路径；搜索强制国家 + 关键词前缀匹配")
public class RegionSearchVO extends RegionVO {

    private static final long serialVersionUID = 1L;

    /** 全路径名称，用 / 连接各层 displayName */
    @Schema(description = "全路径名称：按请求 lang 拼接从国家到当前节点的各层 displayName，用 / 连接（如 中国/北京市/东城区）",
            example = "中国/北京市/东城区", requiredMode = Schema.RequiredMode.REQUIRED)
    private String fullPathName;

    public String getFullPathName() {
        return fullPathName;
    }

    public void setFullPathName(String fullPathName) {
        this.fullPathName = fullPathName;
    }
}
