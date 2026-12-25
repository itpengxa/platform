package com.caopan.platform.geo.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 邮政编码实体（GEO-003）。与 {@code geo_postal_code} 表对应。
 * <p>独立于 {@code geo_region}：城市/区划与邮编是多对多关系。
 * VN 官方邮编按坊/社（L3）对齐到 {@code region_id}/{@code province_region_id}；
 * 其他国家（GeoNames）仅按国家+城市名检索，这两个字段为空。
 * {@code cityNameNorm}/{@code provinceNameNorm} 为归一化检索键，规则见
 * {@code PostalCodeNormalizer}，导入脚本 {@code scripts/geo/30_import_postal_codes.py} 保持一致。</p>
 */
@TableName("geo_postal_code")
public class GeoPostalCode {

    @TableId
    /** 主键 */
    private Long id;
    /** 国家 ISO2 */
    private String countryCode;
    /** 邮政编码 */
    private String postalCode;
    /** 城市/坊社/地名（本地名） */
    private String cityName;
    /** 城市名归一化检索键 */
    private String cityNameNorm;
    /** 省/州/直辖市名（本地名，可空） */
    private String provinceName;
    /** 省名归一化检索键（无省名时为空串） */
    private String provinceNameNorm;
    /** 二级行政区名（GeoNames admin2；IN 县/ID 市/县，可空） */
    private String admin2Name;
    /** 二级行政区归一化检索键（去 Kota/Kabupaten/Provinsi 等前缀，可空） */
    private String admin2Norm;
    /** 命中的基层区划节点 ID（VN 为 L3 坊/社），可空 */
    private Long regionId;
    /** 命中的省级区划节点 ID（VN 为 L2），可空 */
    private Long provinceRegionId;
    /** 纬度 */
    private BigDecimal latitude;
    /** 经度 */
    private BigDecimal longitude;
    /** 数据来源：VN_DIACHI_2026 / GEONAMES */
    private String source;
    /** 来源记录标识（VN 为 ma_xa） */
    private String sourceId;
    /** 状态：1启用 0停用 */
    private Integer status;
    /** 创建时间 */
    private LocalDateTime createdAt;
    /** 更新时间 */
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getCountryCode() { return countryCode; }
    public void setCountryCode(String countryCode) { this.countryCode = countryCode; }
    public String getPostalCode() { return postalCode; }
    public void setPostalCode(String postalCode) { this.postalCode = postalCode; }
    public String getCityName() { return cityName; }
    public void setCityName(String cityName) { this.cityName = cityName; }
    public String getCityNameNorm() { return cityNameNorm; }
    public void setCityNameNorm(String cityNameNorm) { this.cityNameNorm = cityNameNorm; }
    public String getProvinceName() { return provinceName; }
    public void setProvinceName(String provinceName) { this.provinceName = provinceName; }
    public String getProvinceNameNorm() { return provinceNameNorm; }
    public void setProvinceNameNorm(String provinceNameNorm) { this.provinceNameNorm = provinceNameNorm; }
    public String getAdmin2Name() { return admin2Name; }
    public void setAdmin2Name(String admin2Name) { this.admin2Name = admin2Name; }
    public String getAdmin2Norm() { return admin2Norm; }
    public void setAdmin2Norm(String admin2Norm) { this.admin2Norm = admin2Norm; }
    public Long getRegionId() { return regionId; }
    public void setRegionId(Long regionId) { this.regionId = regionId; }
    public Long getProvinceRegionId() { return provinceRegionId; }
    public void setProvinceRegionId(Long provinceRegionId) { this.provinceRegionId = provinceRegionId; }
    public BigDecimal getLatitude() { return latitude; }
    public void setLatitude(BigDecimal latitude) { this.latitude = latitude; }
    public BigDecimal getLongitude() { return longitude; }
    public void setLongitude(BigDecimal longitude) { this.longitude = longitude; }
    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public String getSourceId() { return sourceId; }
    public void setSourceId(String sourceId) { this.sourceId = sourceId; }
    public Integer getStatus() { return status; }
    public void setStatus(Integer status) { this.status = status; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
