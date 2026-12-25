package com.caopan.platform.api.vo;

import io.swagger.v3.oas.annotations.media.Schema;

import java.io.Serializable;

/**
 * 国家视图对象（GEO-001）。
 * <p>返回给客户端的国家摘要信息。列表接口默认不查/不返回 iconBase64（体积大），
 * 字段保留以兼容后续图标接口；displayName 按请求 lang 从 name/nameEn/nameCh 选取。</p>
 */
@Schema(description = "国家/地区摘要视图（GEO-001）：含 ISO 编码、多语言名称、展示名、电话区号与最大层级；"
        + "国家列表接口默认不查询、不下发 iconBase64，displayName 按请求 lang 从 name/nameEn/nameCh 选取")
public class CountryVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 主键 ID（L1 号段约 1~250） */
    @Schema(description = "国家主键 ID（与 geo_region 国家级节点 ID 一致；L1 号段约 1~250）", example = "45",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private Long id;
    /** ISO 3166-1 alpha-2 */
    @Schema(description = "ISO 3166-1 alpha-2 国家/地区编码（大写）", example = "CN",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private String iso2;
    /** ISO 3166-1 alpha-3 */
    @Schema(description = "ISO 3166-1 alpha-3 国家/地区编码（大写）", example = "CHN",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private String iso3;
    /** 本地/缺省名称 */
    @Schema(description = "本地/缺省名称", example = "中国", requiredMode = Schema.RequiredMode.REQUIRED)
    private String name;
    /** 英文名称 */
    @Schema(description = "英文名称（可空）", example = "China")
    private String nameEn;
    /** 中文名称 */
    @Schema(description = "中文名称（可空）", example = "中国")
    private String nameCh;
    /** 按 lang 解析后的展示名 */
    @Schema(description = "按请求 lang（local/en/zh）解析后的展示名；缺省或非法 lang 回退本地名，目标语言名称缺失时回退 name",
            example = "中国", requiredMode = Schema.RequiredMode.REQUIRED)
    private String displayName;
    /** 国旗图标 Base64（列表接口通常为空） */
    @Schema(description = "国旗/国家图标（Base64 或 Emoji 文本，可空）；国家列表接口默认不查询、不下发该字段（通常为 null），"
            + "字段保留以兼容后续图标接口", example = "🇨🇳")
    private String iconBase64;
    /** 国际电话区号 */
    @Schema(description = "国际电话区号（含 + 前缀，可空）", example = "+86")
    private String phoneCode;
    /** 该国数据最大层级（1~5） */
    @Schema(description = "该国区划数据最大层级（1~5，常见 3/4/5）", example = "5",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private Integer maxLevel;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getIso2() { return iso2; }
    public void setIso2(String iso2) { this.iso2 = iso2; }
    public String getIso3() { return iso3; }
    public void setIso3(String iso3) { this.iso3 = iso3; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getNameEn() { return nameEn; }
    public void setNameEn(String nameEn) { this.nameEn = nameEn; }
    public String getNameCh() { return nameCh; }
    public void setNameCh(String nameCh) { this.nameCh = nameCh; }
    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }
    public String getIconBase64() { return iconBase64; }
    public void setIconBase64(String iconBase64) { this.iconBase64 = iconBase64; }
    public String getPhoneCode() { return phoneCode; }
    public void setPhoneCode(String phoneCode) { this.phoneCode = phoneCode; }
    public Integer getMaxLevel() { return maxLevel; }
    public void setMaxLevel(Integer maxLevel) { this.maxLevel = maxLevel; }
}
