package com.caopan.platform.api.vo;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.ArrayList;
import java.util.List;

/**
 * 区划树形视图对象（GEO-001）。
 * <p>继承 {@link RegionVO}，增加嵌套 children，供 {@code getTree} 接口直接渲染可展开树。
 * 深度由请求 depth 控制（通常 1~5），避免无界全量加载。</p>
 */
@Schema(description = "区划树形视图（GEO-001）：在 RegionVO 基础上增加嵌套 children，供树接口直接渲染可展开树；"
        + "深度由请求 depth 控制（通常 1~5），避免无界全量加载")
public class RegionTreeVO extends RegionVO {

    private static final long serialVersionUID = 1L;

    /** 子节点列表（递归） */
    @Schema(description = "子节点列表（递归同 RegionTreeVO 结构）；无子节点时为 []；受 depth 截断未展开的节点 children 为空数组",
            example = "[{\"id\":600000702,\"name\":\"东城区\",\"level\":4}]", requiredMode = Schema.RequiredMode.REQUIRED)
    private List<RegionTreeVO> children = new ArrayList<RegionTreeVO>();

    public List<RegionTreeVO> getChildren() {
        return children;
    }

    public void setChildren(List<RegionTreeVO> children) {
        this.children = children;
    }
}
