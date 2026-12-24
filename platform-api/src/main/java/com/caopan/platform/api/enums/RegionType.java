package com.caopan.platform.api.enums;

/**
 * 区划类型枚举（GEO-001）。
 * <p>对应 geo_region.region_type，表达节点行政类型。
 * 不同国家命名习惯不同（如 PROVINCE / STATE），前端可据此做差异化展示。</p>
 */
public enum RegionType {
    /** 国家 */
    COUNTRY,
    /** 省（常见于中国等） */
    PROVINCE,
    /** 直辖市（中国 北京/天津/上海/重庆） */
    MUNICIPALITY,
    /** 州（常见于美国等） */
    STATE,
    /** 地级：自治州/地区/盟（中国） */
    PREFECTURE,
    /** 城市 */
    CITY,
    /** 市辖区 */
    DISTRICT,
    /** 县 */
    COUNTY,
    /** 街道 */
    STREET,
    /** 镇 */
    TOWN,
    /** 乡/民族乡/苏木/区公所等乡级单位（中国） */
    TOWNSHIP
}
