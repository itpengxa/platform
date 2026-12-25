package com.caopan.platform.geo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 区划缺省上报记录（GEO-002）。
 */
@TableName("geo_region_report")
@Schema(description = "区划缺省上报记录（管理端上报审核分页元素）")
public class GeoRegionReport {

    @TableId(type = IdType.AUTO)
    @Schema(description = "上报记录主键 ID", example = "1001")
    private Long id;
    @Schema(description = "上报来源接入方编码（无身份调用记为 anonymous）", example = "crm")
    private String clientCode;
    @Schema(description = "挂载的父节点区划 ID（用户上报时选择的启用节点）", example = "40000001")
    private Long parentId;
    @Schema(description = "父节点所属国家 ISO2 代码", example = "CN")
    private String countryCode;
    @Schema(description = "上报的缺失区划名称（缺省名称）", example = "三里屯街道")
    private String missingName;
    @Schema(description = "缺失区划英文名称（可空）", example = "Sanlitun Subdistrict")
    private String missingNameEn;
    @Schema(description = "缺失区划中文名称（可空）", example = "三里屯街道")
    private String missingNameCh;
    @Schema(description = "上报备注说明（可空）", example = "地图上未检索到该街道")
    private String remark;
    @Schema(description = "地理编码返回的纬度（WGS84，十进制度；未执行或编码失败时为空）", example = "39.933800")
    private BigDecimal geocodeLat;
    @Schema(description = "地理编码返回的经度（WGS84，十进制度；未执行或编码失败时为空）", example = "116.455100")
    private BigDecimal geocodeLng;
    @Schema(description = "地理编码点与父节点坐标的球面距离（Haversine，公里，保留 3 位小数；父节点无坐标或编码失败时为空）", example = "1.235")
    private BigDecimal distanceKm;
    @Schema(description = "处理结果状态：AUTO_CREATED 命中规则自动创建区划、GEOCODE_FAIL 地理编码失败、DISTANCE_REJECT 距离/归属校验未通过（可人工审核）、ALREADY_EXISTS 同级已存在、PARENT_NO_COORD 父节点无坐标（可人工审核）、MANUAL_CREATED 人工审核通过已创建、REJECTED 人工审核驳回", example = "DISTANCE_REJECT")
    private String resultStatus;
    @Schema(description = "落库或关联后的区划 ID（AUTO_CREATED / MANUAL_CREATED 时有值，其余为空）", example = "50000001")
    private Long regionId;
    @Schema(description = "地理编码原始返回摘要（截断文本，便于排障；可空）", example = "nominatim: 三里屯街道, 朝阳区, 北京市")
    private String geocodeRaw;
    @Schema(description = "上报创建时间", example = "2026-01-15T10:30:00")
    private LocalDateTime createdAt;
    @Schema(description = "记录更新时间（审核或状态变更时刷新）", example = "2026-01-15T11:00:00")
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getClientCode() { return clientCode; }
    public void setClientCode(String clientCode) { this.clientCode = clientCode; }
    public Long getParentId() { return parentId; }
    public void setParentId(Long parentId) { this.parentId = parentId; }
    public String getCountryCode() { return countryCode; }
    public void setCountryCode(String countryCode) { this.countryCode = countryCode; }
    public String getMissingName() { return missingName; }
    public void setMissingName(String missingName) { this.missingName = missingName; }
    public String getMissingNameEn() { return missingNameEn; }
    public void setMissingNameEn(String missingNameEn) { this.missingNameEn = missingNameEn; }
    public String getMissingNameCh() { return missingNameCh; }
    public void setMissingNameCh(String missingNameCh) { this.missingNameCh = missingNameCh; }
    public String getRemark() { return remark; }
    public void setRemark(String remark) { this.remark = remark; }
    public BigDecimal getGeocodeLat() { return geocodeLat; }
    public void setGeocodeLat(BigDecimal geocodeLat) { this.geocodeLat = geocodeLat; }
    public BigDecimal getGeocodeLng() { return geocodeLng; }
    public void setGeocodeLng(BigDecimal geocodeLng) { this.geocodeLng = geocodeLng; }
    public BigDecimal getDistanceKm() { return distanceKm; }
    public void setDistanceKm(BigDecimal distanceKm) { this.distanceKm = distanceKm; }
    public String getResultStatus() { return resultStatus; }
    public void setResultStatus(String resultStatus) { this.resultStatus = resultStatus; }
    public Long getRegionId() { return regionId; }
    public void setRegionId(Long regionId) { this.regionId = regionId; }
    public String getGeocodeRaw() { return geocodeRaw; }
    public void setGeocodeRaw(String geocodeRaw) { this.geocodeRaw = geocodeRaw; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
