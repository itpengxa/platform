package com.caopan.platform.api.service;

import com.caopan.platform.api.vo.CountryVO;
import com.caopan.platform.api.vo.PostalCodeVO;
import com.caopan.platform.api.vo.RegionSearchVO;
import com.caopan.platform.api.vo.RegionTreeVO;
import com.caopan.platform.api.vo.RegionVO;

import java.util.List;

/**
 * 行政区划服务接口（GEO-001）。
 * <p>定义 geo 模块对外只读查询能力：国家列表、子级级联、子树、祖先链、关键词搜索。
 * 由 {@code platform-geo-service} 的 {@code GeoServiceImpl} 实现；HTTP 入口见 {@code GeoController}，
 * 外部调用 SDK 见 {@code GeoHttpClient}。</p>
 * <p>约束要点：search 强制国家维度 + 名称前缀匹配；countries 列表默认不含 icon_base64；
 * 查询侧走 L1 Caffeine → L2 Redis → L3 DB 三级缓存。</p>
 */
public interface GeoService {

    /**
     * 查询启用国家列表，支持语言与关键词过滤。
     * <p>keyword 按 iso2 精确或 name/nameEn/nameCh 前缀匹配；列表默认不返回国旗 Base64。</p>
     *
     * @param lang    语言偏好（local/en/zh，可空）
     * @param keyword 关键词，可空（iso2 或名称前缀）
     * @return 国家列表
     */
    List<CountryVO> listCountries(String lang, String keyword);

    /**
     * 按父节点 ID 查询直属子行政区划列表。
     *
     * @param parentId 父节点 ID（必填，&gt;0）
     * @param lang     语言偏好（local/en/zh，可空）
     * @return 子级区划列表
     */
    List<RegionVO> listChildren(Long parentId, String lang);

    /**
     * 按国家编码（及可选根节点、深度）组装行政区划树。
     *
     * @param countryCode 国家 ISO2 编码
     * @param rootId      根节点 ID，可空（空则从国家级开始）
     * @param depth       深度限制 1~5，可空（缺省由实现归一）
     * @param lang        语言偏好（local/en/zh，可空）
     * @return 树根节点（含嵌套 children）
     */
    RegionTreeVO getTree(String countryCode, Long rootId, Integer depth, String lang);

    /**
     * 按区划 ID 回显从国家到当前节点的有序祖先链。
     *
     * @param id   区划 ID
     * @param lang 语言偏好（local/en/zh，可空）
     * @return 祖先链（国家→…→当前）
     */
    List<RegionVO> getPath(Long id, String lang);

    /**
     * 按关键词搜索行政区划，返回命中节点及全路径名称。
     * <p>必须指定 countryCode；关键词对 name/nameEn/nameCh 做前缀匹配（非前后模糊）。</p>
     *
     * @param keyword     关键词（必填，建议 ≥2 字）
     * @param countryCode 国家 ISO2 编码（必填）
     * @param level       层级过滤，可空
     * @param limit       返回条数上限
     * @param lang        语言偏好（local/en/zh，可空）
     * @return 搜索结果列表（含 fullPathName）
     */
    List<RegionSearchVO> search(String keyword, String countryCode, Integer level, Integer limit, String lang);

    /**
     * 按「国家 + 城市名」或「区划节点」查邮政编码（GEO-003）。
     * <p>城市名会做去音调/去空格/去行政前缀归一化后匹配；也可传命中的区划节点 ID：
     * L1 返回该国邮编（截断至 limit）；L2 返回该省下邮编；L3 返回该节点邮编；
     * L4/L5 先沿父链找 L3 节点（如 VN 坊/社）继承其邮编，未命中再按节点名回退。</p>
     * <p>一个城市/省级单位通常对应多个邮编，返回列表（最多 limit 条）；
     * 国家不存在抛 COUNTRY_NOT_FOUND，区划节点不存在/不属于该国家抛 REGION_NOT_FOUND。</p>
     *
     * @param countryCode 国家 ISO2 编码（必填）
     * @param city        城市/坊社名（可空；与 regionId 至少传一个）
     * @param regionId    区划节点 ID（可空；与 city 至少传一个）
     * @param limit       返回条数上限 1~100，缺省 20
     * @return 邮编列表
     */
    List<PostalCodeVO> lookupPostalCodes(String countryCode, String city, Long regionId, Integer limit);
}
