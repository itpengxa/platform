package com.caopan.platform.api.vo;

import io.swagger.v3.oas.annotations.media.Schema;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * IP 定位结果（GEO-004 高保功能：IP → 经纬度 → 详细地址 + 邮编）。
 * <p>经纬度由可配置 IP 定位供应商给出；详细地址优先复用本库反查（{@code /geocode/reverse}），
 * 本库无覆盖时由地图供应商补齐；{@code address.postcode} 与 {@code postalCode}/{@code postcodes}
 * 始终尽量给出邮编（IP 供应商 ZIP 优先，其次本库 geo_postal_code 反查）。</p>
 * <p>JDK 8 兼容 POJO（platform-api 约束，不使用 record）。</p>
 */
@Schema(description = "IP 定位结果（GEO-004）：IP → 经纬度 → 详细地址 + 邮编；合并 IP 定位供应商（ip-api/ipinfo）"
        + "与国家省市、本库/地图反查的分层地址及邮编（postalCode/postcodes/address.postcode）")
public class IpLocationVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 归一化后的查询 IP（经校验为公网 IP 字面量） */
    @Schema(description = "归一化后的查询 IP（经校验为公网 IPv4/IPv6 字面量；私网/回环/保留/非法地址返回 40004 IP_INVALID）",
            example = "8.8.8.8", requiredMode = Schema.RequiredMode.REQUIRED)
    private String ip;
    /** 纬度（IP 供应商坐标，WGS84；范围 -90~90） */
    @Schema(description = "纬度（WGS84，IP 定位供应商给出的城市级估算坐标、非 GPS 精确位置；范围 -90~90）",
            example = "39.03", requiredMode = Schema.RequiredMode.REQUIRED)
    private Double latitude;
    /** 经度（IP 供应商坐标，WGS84；范围 -180~180） */
    @Schema(description = "经度（WGS84，IP 定位供应商给出的城市级估算坐标；范围 -180~180）",
            example = "-77.5", requiredMode = Schema.RequiredMode.REQUIRED)
    private Double longitude;
    /** ISO2 国家码（大写） */
    @Schema(description = "国家/地区 ISO2 编码（大写；IP 供应商返回，缺失时尝试由 address.country_code 补齐）", example = "US")
    private String countryCode;
    /** 国家名（供应商英文名；反向匹配成功时以本库路径语义补充 address.country） */
    @Schema(description = "国家名（IP 供应商返回，通常为英文名；供应商缺失时回退 address.country 的本地化名称）", example = "United States")
    private String country;
    /** 一级行政区名（供应商 region，如 California / Virginia） */
    @Schema(description = "一级行政区名（IP 供应商 region，如 California / Virginia）", example = "Virginia")
    private String region;
    /** 城市名（供应商 city） */
    @Schema(description = "城市名（IP 供应商 city；本库反查可补齐）", example = "Ashburn")
    private String city;
    /** 主邮编（IP 供应商 postal 优先；否则取详细地址反查/供应商地址中的 postcode） */
    @Schema(description = "主邮编：IP 供应商 ZIP 优先，其次本库/地图反查邮编或 address.postcode；能获取到邮编时必写入并同步 address.postcode，"
            + "上游均无邮编时为 null", example = "20149")
    private String postalCode;
    /** 候选邮编列表（主邮编在前，去重，最多 20 条） */
    @Schema(description = "候选邮编列表（主邮编在前、去重、最多 20 条）；仅当反查达到城市/街道级细节时才并入反查候选，"
            + "粗匹配（仅州/国家）只保留主邮编", example = "[\"20149\",\"20147\"]")
    private List<String> postcodes = new ArrayList<>();
    /** 详细地址展示串（优先本库反查 display_name；否则由供应商 city/region/country 拼接） */
    @Schema(description = "详细地址展示串：反查命中城市/街道级细节时用其完整路径（如 Australia/Queensland/Brisbane (C)/South Brisbane），"
            + "否则用 IP 供应商的「市, 州, 国家」拼接（如 Ashburn, Virginia, United States）；均无时回退 IP",
            example = "Ashburn, Virginia, United States", requiredMode = Schema.RequiredMode.REQUIRED)
    private String displayName;
    /** 分层地址（country/state/city/county/road/postcode 等；postcode 必有则写入） */
    @Schema(description = "分层地址键值对：合并本库/地图反查的 address 与 IP 供应商字段，可能含 country、country_code、state、"
            + "state_code/state_type、city、city_code/city_type、county、county_code/county_type、road、road_code/road_type、"
            + "ISO3166-2-lvl4 等；能获取到邮编时必写入 postcode 键",
            example = "{\"country\":\"美国\",\"country_code\":\"us\",\"state\":\"Virginia\",\"state_code\":\"US-VA\",\"city\":\"Ashburn\",\"postcode\":\"20149\"}",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private Map<String, String> address = new LinkedHashMap<>();
    /** 本库命中的区划节点 ID（未命中为 null） */
    @Schema(description = "本库反查命中的区划节点 ID（通常为 L2~L5）；未命中或反查异常时为 null", example = "20006487")
    private Long regionId;
    /** 本库命中的地址类型（如 CITY / STREET / PROVINCE；未命中为 null） */
    @Schema(description = "本库反查命中的地址类型（如 STATE/CITY/DISTRICT/STREET 等 regionType；未命中为 null）", example = "STATE")
    private String addresstype;
    /** IP 定位来源（如 ipinfo / ip-api） */
    @Schema(description = "IP 定位来源（如 ip-api / ipinfo）", example = "ip-api", requiredMode = Schema.RequiredMode.REQUIRED)
    private String source;
    /** 详细地址来源（local / nominatim / none / ip-only） */
    @Schema(description = "详细地址来源：local=本库反查命中；nominatim 等=回退地图供应商；ip-only=反查异常仅返回 IP 供应商字段"
            + "（少数情况为 none）", example = "nominatim", requiredMode = Schema.RequiredMode.REQUIRED)
    private String reverseSource;
    /** 数据许可/来源说明 */
    @Schema(description = "数据许可/来源说明（本库反查命中为本地数据说明，回退地图供应商为 OSM 等许可说明）",
            example = "本库坐标未命中，已回退地图供应商（OpenStreetMap 等）名匹配；供应商数据可能不准确。")
    private String licence;
    /** IP 供应商返回的时区（可空） */
    @Schema(description = "IP 供应商返回的时区（可空，如 America/New_York）", example = "America/New_York")
    private String timezone;
    /** IP 供应商返回的运营商/组织（可空） */
    @Schema(description = "IP 供应商返回的运营商/组织（可空，如 Google LLC）", example = "Google LLC")
    private String isp;

    public String getIp() { return ip; }
    public void setIp(String ip) { this.ip = ip; }
    public Double getLatitude() { return latitude; }
    public void setLatitude(Double latitude) { this.latitude = latitude; }
    public Double getLongitude() { return longitude; }
    public void setLongitude(Double longitude) { this.longitude = longitude; }
    public String getCountryCode() { return countryCode; }
    public void setCountryCode(String countryCode) { this.countryCode = countryCode; }
    public String getCountry() { return country; }
    public void setCountry(String country) { this.country = country; }
    public String getRegion() { return region; }
    public void setRegion(String region) { this.region = region; }
    public String getCity() { return city; }
    public void setCity(String city) { this.city = city; }
    public String getPostalCode() { return postalCode; }
    public void setPostalCode(String postalCode) { this.postalCode = postalCode; }
    public List<String> getPostcodes() { return postcodes; }
    public void setPostcodes(List<String> postcodes) { this.postcodes = postcodes; }
    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }
    public Map<String, String> getAddress() { return address; }
    public void setAddress(Map<String, String> address) { this.address = address; }
    public Long getRegionId() { return regionId; }
    public void setRegionId(Long regionId) { this.regionId = regionId; }
    public String getAddresstype() { return addresstype; }
    public void setAddresstype(String addresstype) { this.addresstype = addresstype; }
    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public String getReverseSource() { return reverseSource; }
    public void setReverseSource(String reverseSource) { this.reverseSource = reverseSource; }
    public String getLicence() { return licence; }
    public void setLicence(String licence) { this.licence = licence; }
    public String getTimezone() { return timezone; }
    public void setTimezone(String timezone) { this.timezone = timezone; }
    public String getIsp() { return isp; }
    public void setIsp(String isp) { this.isp = isp; }
}
