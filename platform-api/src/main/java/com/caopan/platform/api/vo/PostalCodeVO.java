package com.caopan.platform.api.vo;

import io.swagger.v3.oas.annotations.media.Schema;

import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 邮政编码视图对象（GEO-003）。
 * <p>按「国家 + 城市/区划」查询邮编的结果项。邮编与行政区划是多对多关系
 * （一个城市/省级单位通常对应多个邮编），因此接口返回列表而非单值。</p>
 * <p>{@code regionId} / {@code provinceRegionId} 为已对齐的区划节点 ID：
 * 当前 VN 官方邮编按坊/社（L3）对齐，可直连 {@code geo_region}；
 * 其他国家（GeoNames）仅提供国家+城市名检索，这两个字段为空。</p>
 */
@Schema(description = "邮政编码视图（GEO-003）：按「国家 + 城市/区划」查询的邮编结果项；邮编与行政区划多对多（一城多码）故返回列表；"
        + "regionId/provinceRegionId 为已对齐的区划节点 ID（未对齐为 null）")
public class PostalCodeVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 国家 ISO2 */
    @Schema(description = "国家 ISO2 编码（大写）", example = "VN", requiredMode = Schema.RequiredMode.REQUIRED)
    private String countryCode;
    /** 邮政编码（VN 为 5 位新邮编；其他国家按来源原样） */
    @Schema(description = "邮政编码（VN 为 5 位新邮编；JP 为 7 位；US 为 5 位；BR 形如 69945-000；其他国家按来源原样）",
            example = "11120", requiredMode = Schema.RequiredMode.REQUIRED)
    private String postalCode;
    /** 城市/坊社/地名（本地名） */
    @Schema(description = "城市/坊社/地名（本地名；JP 为市区町村/町域，US 为城市名）", example = "Phường Ba Đình",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private String cityName;
    /** 省/州/直辖市名（本地名，可空） */
    @Schema(description = "省/州/直辖市名（本地名，可空）", example = "Thành phố Hà Nội")
    private String provinceName;
    /** 二级行政区名（GeoNames admin2；IN 县/ID 市·县，可空） */
    @Schema(description = "二级行政区名（GeoNames admin2，可空；如 IN 县、ID 市/县，用于核对）", example = "Kota Bandung")
    private String admin2Name;
    /** 命中的基层区划节点 ID（VN 为 L3 坊/社），可空 */
    @Schema(description = "命中的基层区划节点 ID（已对齐时）：VN 为 L3 坊/社，JP 为 L3/L4 市区町村/町域，GEONAMES 补全后部分 L3/L4 亦可对齐；未对齐为 null",
            example = "30000000")
    private Long regionId;
    /** 命中的省级区划节点 ID（VN 为 L2），可空 */
    @Schema(description = "命中的省级区划节点 ID（已对齐时）：VN/JP 为 L2 省/都道府县；未对齐为 null", example = "20000000")
    private Long provinceRegionId;
    /** 纬度（可空） */
    @Schema(description = "纬度（WGS84，可空）", example = "21.0314718")
    private BigDecimal latitude;
    /** 经度（可空） */
    @Schema(description = "经度（WGS84，可空）", example = "105.8407847")
    private BigDecimal longitude;
    /** 数据来源：VN_DIACHI_2026 / GEONAMES */
    @Schema(description = "数据来源编码：VN_DIACHI_2026（越南官方 2025 新邮编）、JP_JAPANPOST_2026（日本郵便官方 KEN_ALL）、"
            + "GEONAMES（全球社区兜底）", example = "VN_DIACHI_2026", requiredMode = Schema.RequiredMode.REQUIRED)
    private String source;

    public String getCountryCode() { return countryCode; }
    public void setCountryCode(String countryCode) { this.countryCode = countryCode; }
    public String getPostalCode() { return postalCode; }
    public void setPostalCode(String postalCode) { this.postalCode = postalCode; }
    public String getCityName() { return cityName; }
    public void setCityName(String cityName) { this.cityName = cityName; }
    public String getProvinceName() { return provinceName; }
    public void setProvinceName(String provinceName) { this.provinceName = provinceName; }
    public String getAdmin2Name() { return admin2Name; }
    public void setAdmin2Name(String admin2Name) { this.admin2Name = admin2Name; }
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
}
