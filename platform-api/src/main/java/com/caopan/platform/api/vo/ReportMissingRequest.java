package com.caopan.platform.api.vo;

/**
 * 用户侧缺省区划上报请求（GEO-002 契约；platform-api 需 JDK 8 兼容，使用 POJO 而非 record）。
 */
public class ReportMissingRequest {

    private Long parentId;
    private String missingName;
    private String missingNameEn;
    private String missingNameCh;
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
