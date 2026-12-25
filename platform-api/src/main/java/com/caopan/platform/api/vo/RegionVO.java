package com.caopan.platform.api.vo;

import io.swagger.v3.oas.annotations.media.Schema;

import java.io.Serializable;

/**
 * 区划平级视图对象（GEO-001）。
 * <p>用于子级列表与祖先链回显。isLeaf 标识是否末级，前端据此决定是否继续级联下钻。
 * ID 号段约定：L1 国家约 1~250，L2 省州 2 亿+，L3 城市 3 亿+，L4 区县 4 亿+，L5 街镇 5 亿+。</p>
 */
@Schema(description = "行政区划平级视图（GEO-001）：用于直属子级列表、祖先链回显以及搜索/树节点；"
        + "displayName 按请求 lang 解析，ID 号段随数据来源分配（L1 约 1~250，VN L2~L5 为 2/3/4/5 亿+，CN 为 600000701 起）")
public class RegionVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 主键 ID */
    @Schema(description = "区划节点主键 ID（L1 约 1~250；L2~L5 按数据来源分配，如 VN 为 2/3/4/5 亿+、CN 为 600000701 起）",
            example = "600000701", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long id;
    /** 父节点 ID，国家为 0 */
    @Schema(description = "父节点 ID；国家级（L1）节点固定为 0", example = "45",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private Long parentId;
    /** 所属国家 ISO2 编码 */
    @Schema(description = "所属国家/地区 ISO2 编码（大写）", example = "CN",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private String countryCode;
    /** 行政编码 */
    @Schema(description = "行政编码（非邮编；如 CN 为 6 位 NBS 风格码 110000/110101，US 州为 US-CA，VN 为 GSO 码；部分节点可空）",
            example = "110000")
    private String code;
    /** 本地/缺省名称 */
    @Schema(description = "本地/缺省名称", example = "北京市", requiredMode = Schema.RequiredMode.REQUIRED)
    private String name;
    /** 英文名称 */
    @Schema(description = "英文名称（可空）", example = "Beijing")
    private String nameEn;
    /** 中文名称 */
    @Schema(description = "中文名称（可空）", example = "北京市")
    private String nameCh;
    /** 按 lang 解析后的展示名 */
    @Schema(description = "按请求 lang（local/en/zh）解析后的展示名；缺省或非法 lang 回退本地名，目标语言名称缺失时回退 name",
            example = "北京市", requiredMode = Schema.RequiredMode.REQUIRED)
    private String displayName;
    /** 层级：1国家 2省州 3城市 4区县 5街镇 */
    @Schema(description = "层级：1=国家、2=省/州/直辖市、3=城市/地级、4=区县、5=街道/乡镇", example = "2",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private Integer level;
    /** 区划类型枚举字符串，对应 {@link com.caopan.platform.api.enums.RegionType} */
    @Schema(description = "区划类型枚举字符串（对应 RegionType）：常见 COUNTRY/PROVINCE/MUNICIPALITY/STATE/PREFECTURE/CITY/"
            + "DISTRICT/COUNTY/STREET/TOWN/TOWNSHIP 等；OSM 导入数据还可能出现 WARD/VILLAGE/HAMLET/NEIGHBOURHOOD 等，"
            + "用户上报自动创建节点为小写 province/city/district/street，实际值以数据为准", example = "MUNICIPALITY",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private String regionType;
    /** 物化路径，如 /1/200000001/300000010/ */
    @Schema(description = "物化路径（从根到当前节点，含首尾 /），如 /45/600000701/；可据此一次取整条祖先链",
            example = "/45/600000701/", requiredMode = Schema.RequiredMode.REQUIRED)
    private String path;
    /** 是否末级（无子节点） */
    @Schema(description = "是否末级节点（无子节点）；children/search/path 按实际子节点数判定，tree 按本次 depth 加载到的 children 判定"
            + "（被 depth 截断的节点也可能为 true）", example = "false", requiredMode = Schema.RequiredMode.REQUIRED)
    private Boolean isLeaf;
    /** 纬度（可空） */
    @Schema(description = "纬度（WGS84，可空；L5 街道/乡镇等节点通常无坐标）", example = "39.9027752")
    private java.math.BigDecimal latitude;
    /** 经度（可空） */
    @Schema(description = "经度（WGS84，可空）", example = "116.4011438")
    private java.math.BigDecimal longitude;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getParentId() { return parentId; }
    public void setParentId(Long parentId) { this.parentId = parentId; }
    public String getCountryCode() { return countryCode; }
    public void setCountryCode(String countryCode) { this.countryCode = countryCode; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getNameEn() { return nameEn; }
    public void setNameEn(String nameEn) { this.nameEn = nameEn; }
    public String getNameCh() { return nameCh; }
    public void setNameCh(String nameCh) { this.nameCh = nameCh; }
    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }
    public Integer getLevel() { return level; }
    public void setLevel(Integer level) { this.level = level; }
    public String getRegionType() { return regionType; }
    public void setRegionType(String regionType) { this.regionType = regionType; }
    public String getPath() { return path; }
    public void setPath(String path) { this.path = path; }
    public Boolean getIsLeaf() { return isLeaf; }
    public void setIsLeaf(Boolean isLeaf) { this.isLeaf = isLeaf; }
    public java.math.BigDecimal getLatitude() { return latitude; }
    public void setLatitude(java.math.BigDecimal latitude) { this.latitude = latitude; }
    public java.math.BigDecimal getLongitude() { return longitude; }
    public void setLongitude(java.math.BigDecimal longitude) { this.longitude = longitude; }
}
