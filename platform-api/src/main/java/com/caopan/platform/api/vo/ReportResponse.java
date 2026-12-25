package com.caopan.platform.api.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 用户侧缺省区划上报结果（GEO-002 契约；platform-api 需 JDK 8 兼容，使用 POJO 而非 record）。
 */
@Schema(description = "用户侧缺省区划上报结果（GEO-002）：返回上报记录 ID、处理状态与自动建区结果；"
        + "同步处理可能为 AUTO_CREATED / ALREADY_EXISTS / GEOCODE_FAIL / DISTANCE_REJECT / PARENT_NO_COORD，"
        + "管理端审核后为 MANUAL_CREATED / REJECTED")
public class ReportResponse {

    @Schema(description = "上报记录 ID（geo_region_report.id）", example = "1024", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long reportId;
    @Schema(description = "处理结果状态：AUTO_CREATED=已自动创建区划；ALREADY_EXISTS=同父同名区划已存在；GEOCODE_FAIL=地理编码失败；"
            + "DISTANCE_REJECT=归属/距离校验未通过未自动创建；PARENT_NO_COORD=父节点缺坐标未自动创建；"
            + "MANUAL_CREATED=管理端审核通过后手动创建；REJECTED=管理端审核驳回", example = "AUTO_CREATED",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private String resultStatus;
    @Schema(description = "落库后的区划节点 ID：仅 AUTO_CREATED 时为自动新建节点 ID；未创建（ALREADY_EXISTS/GEOCODE_FAIL/"
            + "DISTANCE_REJECT/PARENT_NO_COORD 等）时为 null", example = "600042609")
    private Long regionId;
    @Schema(description = "地理编码结果是否归属父区划（按地图结果名称/地址字段包含父节点 name/nameEn/nameCh 判定，非几何计算）；"
            + "未执行地理编码（如首次判重命中）或地理编码失败时为 false", example = "true",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private Boolean underParent;
    @Schema(description = "父节点坐标与地理编码结果坐标间的球面距离（km，保留 3 位小数）；未执行地理编码、地理编码失败或父节点无坐标时为 null",
            example = "1.234")
    private Double distanceKm;
    @Schema(description = "处理结果提示信息（英文，如 \"Region already exists under parent\" / \"Geocode failed\"）；"
            + "自动创建成功等场景可能为 null", example = "Region already exists under parent")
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
