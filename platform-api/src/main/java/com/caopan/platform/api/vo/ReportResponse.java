package com.caopan.platform.api.vo;

/**
 * 用户侧缺省区划上报结果（GEO-002 契约；platform-api 需 JDK 8 兼容，使用 POJO 而非 record）。
 */
public class ReportResponse {

    private Long reportId;
    private String resultStatus;
    private Long regionId;
    private Boolean underParent;
    private Double distanceKm;
    private String message;

    public ReportResponse() {
    }

    public ReportResponse(Long reportId, String resultStatus, Long regionId,
                          Boolean underParent, Double distanceKm, String message) {
        this.reportId = reportId;
        this.resultStatus = resultStatus;
        this.regionId = regionId;
        this.underParent = underParent;
        this.distanceKm = distanceKm;
        this.message = message;
    }

    public Long getReportId() {
        return reportId;
    }

    public void setReportId(Long reportId) {
        this.reportId = reportId;
    }

    public String getResultStatus() {
        return resultStatus;
    }

    public void setResultStatus(String resultStatus) {
        this.resultStatus = resultStatus;
    }

    public Long getRegionId() {
        return regionId;
    }

    public void setRegionId(Long regionId) {
        this.regionId = regionId;
    }

    public Boolean getUnderParent() {
        return underParent;
    }

    public void setUnderParent(Boolean underParent) {
        this.underParent = underParent;
    }

    public Double getDistanceKm() {
        return distanceKm;
    }

    public void setDistanceKm(Double distanceKm) {
        this.distanceKm = distanceKm;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
