package com.caopan.platform.api.vo;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 经纬度反查结果（Nominatim 风格精简结构）。
 * <p>优先本库近邻；无覆盖时回退地图供应商。字段命名对齐 Nominatim，便于前端复用。</p>
 */
@Schema(description = "经纬度反查结果（GEO-004，Nominatim 风格精简结构）：优先本库 geo_region 坐标近邻（clazz=local），"
        + "无覆盖时回退地图供应商；返回分层地址与邮编（postcode/postcodes/address.postcode）")
public class ReverseGeocodeVO implements Serializable {

    private static final long serialVersionUID = 3L;

    /** 命中区划 ID（本库）或供应商 place_id */
    @Schema(description = "命中区划 ID：本库命中为 geo_region.id；回退地图供应商时为供应商 place_id；无命中为 null",
            example = "30000017")
    private Long id;
    /** 数据来源说明 */
    @Schema(description = "数据许可/来源说明：本库命中为本地数据说明，回退地图供应商为 OSM 等许可说明",
            example = "结果来自本库 geo_region 坐标近邻；仅当本库无坐标覆盖时才会回退地图供应商。",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private String licence;
    /** 请求纬度（字符串，对齐 Nominatim） */
    @Schema(description = "请求纬度（字符串，保留 7 位小数，对齐 Nominatim 命名；范围 -90~90）",
            example = "21.0314718", requiredMode = Schema.RequiredMode.REQUIRED)
    private String lat;
    /** 请求经度 */
    @Schema(description = "请求经度（字符串，保留 7 位小数；范围 -180~180）",
            example = "105.8407847", requiredMode = Schema.RequiredMode.REQUIRED)
    private String lon;
    /** local / nominatim / … */
    @Schema(description = "反查来源标识（JSON 字段名 class，对齐 Nominatim）：local=本库坐标近邻命中；nominatim 等=回退地图供应商；"
            + "无结果时通常为当前供应商名", example = "local", requiredMode = Schema.RequiredMode.REQUIRED)
    private String clazz;
    @Schema(description = "地点重要度排名（JSON 字段名 place_rank）：本库命中按层级映射（L1=4、L2=8、L3=14、L4=18、L5=26，街道类型=26）；"
            + "回退供应商时取供应商 place_rank；无结果为 null", example = "14")
    private Integer placeRank;
    @Schema(description = "地点重要度（Nominatim importance，约 0~1）；本库命中通常为 null，回退地图供应商时带回", example = "0.55")
    private Double importance;
    /** 如 STREET / WARD / PROVINCE */
    @Schema(description = "地址类型：本库命中为末级节点 regionType（如 COUNTRY/PROVINCE/STATE/CITY/DISTRICT/COUNTY/STREET/WARD 等）；"
            + "回退供应商时为供应商 addressType/type；无结果为 null", example = "WARD")
    private String addresstype;
    @Schema(description = "地点/区划名称：本库命中为路径末级 displayName；回退供应商时为供应商 name（缺失回退 display_name）；无结果为 null",
            example = "Phường Văn Miếu - Quốc Tử Giám")
    private String name;
    @Schema(description = "完整展示名（JSON 字段名 display_name）：本库命中为祖先链 displayName 用 / 拼接（如 越南/河内市/Phường Văn Miếu - Quốc Tử Giám）；"
            + "回退供应商时为供应商 display_name；无结果为 null", example = "越南/河内市/Phường Văn Miếu - Quốc Tử Giám")
    private String displayName;
    /** 精简接口固定为 null（不回传供应商大对象） */
    @Schema(description = "保留字段：精简接口固定为 null（不回传供应商大对象）")
    private Object osm;
    /** 分层地址：road/county/state/country/postcode 及 *_code / *_type */
    @Schema(description = "分层地址键值对：本库命中由祖先链生成，可能含 country、country_code、state、state_code/state_type、"
            + "city 或 county 及 _code/_type、road 及 _code/_type、ISO3166-2-lvl4；回退供应商时为供应商 address 原键值；"
            + "有主邮编时写入 postcode 键",
            example = "{\"country\":\"越南\",\"country_code\":\"vn\",\"state\":\"河内市\",\"state_code\":\"01\",\"state_type\":\"CITY\",\"county\":\"Phường Văn Miếu - Quốc Tử Giám\",\"county_code\":\"00226\",\"county_type\":\"WARD\",\"ISO3166-2-lvl4\":\"VN-01\",\"postcode\":\"11508\"}",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private Map<String, String> address = new LinkedHashMap<>();
    @Schema(description = "边界框（Nominatim boundingbox，字符串数组，顺序为南纬、北纬、西经、东经）；本库命中时为空数组 []",
            example = "[]", requiredMode = Schema.RequiredMode.REQUIRED)
    private List<String> boundingbox = new ArrayList<>();
    /** 主邮编（本库 geo_postal_code 反查或地图供应商返回；同时写入 address.postcode） */
    @Schema(description = "主邮编：优先地图供应商返回的 address.postcode，其次本库按命中区划（L2~L5）反查所得；同时写入 address.postcode；"
            + "无邮编时为 null", example = "11508")
    private String postcode;
    /** 命中区划/坐标对应的候选邮编列表（主邮编在前，去重，最多 20 条） */
    @Schema(description = "候选邮编列表（主邮编在前、去重、最多 20 条）：地图供应商 postcode 与本库按命中区划反查的邮编合并；无邮编时为空数组 []",
            example = "[\"11508\"]", requiredMode = Schema.RequiredMode.REQUIRED)
    private List<String> postcodes = new ArrayList<>();

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getLicence() { return licence; }
    public void setLicence(String licence) { this.licence = licence; }
    public String getLat() { return lat; }
    public void setLat(String lat) { this.lat = lat; }
    public String getLon() { return lon; }
    public void setLon(String lon) { this.lon = lon; }
    @JsonProperty("class")
    public String getClazz() { return clazz; }
    @JsonProperty("class")
    public void setClazz(String clazz) { this.clazz = clazz; }
    @JsonProperty("place_rank")
    public Integer getPlaceRank() { return placeRank; }
    @JsonProperty("place_rank")
    public void setPlaceRank(Integer placeRank) { this.placeRank = placeRank; }
    public Double getImportance() { return importance; }
    public void setImportance(Double importance) { this.importance = importance; }
    public String getAddresstype() { return addresstype; }
    public void setAddresstype(String addresstype) { this.addresstype = addresstype; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    @JsonProperty("display_name")
    public String getDisplayName() { return displayName; }
    @JsonProperty("display_name")
    public void setDisplayName(String displayName) { this.displayName = displayName; }
    public Object getOsm() { return osm; }
    public void setOsm(Object osm) { this.osm = osm; }
    public Map<String, String> getAddress() { return address; }
    public void setAddress(Map<String, String> address) { this.address = address; }
    public List<String> getBoundingbox() { return boundingbox; }
    public void setBoundingbox(List<String> boundingbox) { this.boundingbox = boundingbox; }
    public String getPostcode() { return postcode; }
    public void setPostcode(String postcode) { this.postcode = postcode; }
    public List<String> getPostcodes() { return postcodes; }
    public void setPostcodes(List<String> postcodes) { this.postcodes = postcodes; }
}
