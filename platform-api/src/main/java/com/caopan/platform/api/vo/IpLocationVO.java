package com.caopan.platform.api.vo;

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
public class IpLocationVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 归一化后的查询 IP（经校验为公网 IP 字面量） */
    private String ip;
    /** 纬度（IP 供应商坐标，WGS84；范围 -90~90） */
    private Double latitude;
    /** 经度（IP 供应商坐标，WGS84；范围 -180~180） */
    private Double longitude;
    /** ISO2 国家码（大写） */
    private String countryCode;
    /** 国家名（供应商英文名；反向匹配成功时以本库路径语义补充 address.country） */
    private String country;
    /** 一级行政区名（供应商 region，如 California / Virginia） */
    private String region;
    /** 城市名（供应商 city） */
    private String city;
    /** 主邮编（IP 供应商 postal 优先；否则取详细地址反查/供应商地址中的 postcode） */
    private String postalCode;
    /** 候选邮编列表（主邮编在前，去重，最多 20 条） */
    private List<String> postcodes = new ArrayList<>();
    /** 详细地址展示串（优先本库反查 display_name；否则由供应商 city/region/country 拼接） */
    private String displayName;
    /** 分层地址（country/state/city/county/road/postcode 等；postcode 必有则写入） */
    private Map<String, String> address = new LinkedHashMap<>();
    /** 本库命中的区划节点 ID（未命中为 null） */
    private Long regionId;
    /** 本库命中的地址类型（如 CITY / STREET / PROVINCE；未命中为 null） */
    private String addresstype;
    /** IP 定位来源（如 ipinfo / ip-api） */
    private String source;
    /** 详细地址来源（local / nominatim / none / ip-only） */
    private String reverseSource;
    /** 数据许可/来源说明 */
    private String licence;
    /** IP 供应商返回的时区（可空） */
    private String timezone;
    /** IP 供应商返回的运营商/组织（可空） */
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
