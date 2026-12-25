package com.caopan.platform.api.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 用户侧缺省区划上报请求（GEO-002 契约；platform-api 需 JDK 8 兼容，使用 POJO 而非 record）。
 */
@Schema(description = "用户侧缺省区划上报请求（GEO-002）：parentId 与 missingName 必填，其余可选；"
        + "父节点须存在且启用（自动建区时父节点层级 ≤4），同父同名已存在时返回 ALREADY_EXISTS")
public class ReportMissingRequest {

    @Schema(description = "挂载的父区划节点 ID（必填，>0 且对应启用节点；自动建区要求父节点层级 ≤4）",
            example = "600000702", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long parentId;
    @Schema(description = "缺失区划名称（必填，非空；作为新节点 name，最长 128 字符）", example = "新街道", requiredMode = Schema.RequiredMode.REQUIRED)
    private String missingName;
    @Schema(description = "缺失区划英文名称（可空；作为新节点 nameEn，最长 128 字符）", example = "Xin Jie Dao")
    private String missingNameEn;
    @Schema(description = "缺失区划中文名称（可空；作为新节点 nameCh，最长 128 字符）", example = "新街道")
    private String missingNameCh;
    @Schema(description = "上报备注/说明（可空；最长 512 字符，便于管理端审核）", example = "地图与官方数据均未收录该街道，建议补充")
    private String remark;

    public ReportMissingRequest() {
    }

    public ReportMissingRequest(Long parentId, String missingName, String missingNameEn,
                                String missingNameCh, String remark) {
        this.parentId = parentId;
        this.missingName = missingName;
        this.missingNameEn = missingNameEn;
        this.missingNameCh = missingNameCh;
        this.remark = remark;
    }

    public Long getParentId() {
        return parentId;
    }

    public void setParentId(Long parentId) {
        this.parentId = parentId;
    }

    public String getMissingName() {
        return missingName;
    }

    public void setMissingName(String missingName) {
        this.missingName = missingName;
    }

    public String getMissingNameEn() {
        return missingNameEn;
    }

    public void setMissingNameEn(String missingNameEn) {
        this.missingNameEn = missingNameEn;
    }

    public String getMissingNameCh() {
        return missingNameCh;
    }

    public void setMissingNameCh(String missingNameCh) {
        this.missingNameCh = missingNameCh;
    }

    public String getRemark() {
        return remark;
    }

    public void setRemark(String remark) {
        this.remark = remark;
    }
}
