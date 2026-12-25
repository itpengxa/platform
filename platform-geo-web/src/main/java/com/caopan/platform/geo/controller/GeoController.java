package com.caopan.platform.geo.controller;

import com.caopan.platform.api.GeoApiPaths;
import com.caopan.platform.api.annotation.GeoApi;
import com.caopan.platform.api.service.GeoService;
import com.caopan.platform.api.vo.CountryVO;
import com.caopan.platform.api.vo.RegionSearchVO;
import com.caopan.platform.api.vo.RegionTreeVO;
import com.caopan.platform.api.vo.RegionVO;
import com.caopan.platform.common.api.Result;
import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 行政区划 REST 控制器（GEO-001 / platform-geo-web）。
 * <p>过滤器：IP 限流（{@code platform.geo.rate-limit.enabled}）在前；
 * 切面 DB Token 鉴权（{@code platform.geo.auth.enabled}）在 Controller 外层。
 * Token 由 {@code POST /api/platform/v1/auth/token/issue} 无鉴权签发。</p>
 */
@GeoApi
@RestController
@RequestMapping(GeoApiPaths.GEO_V1)
@Tag(name = "区划查询", description = "国家列表、行政区划子级/树/祖先链/关键词搜索（用户侧只读；统一返回 Result 包装）")
public class GeoController {

    private final GeoService geoService;

    /**
     * 注入依赖构造。
     *
     * @param geoService 行政区划服务
     */
    public GeoController(GeoService geoService) {
        this.geoService = geoService;
    }

    /**
     * 查询启用国家列表（默认不含 icon_base64）。
     *
     * @param lang    语言偏好（local/en/zh，可空）
     * @param keyword 关键词，可空（iso2 或名称前缀）
     * @return 统一包装的国家列表
     */
    @GetMapping(GeoApiPaths.COUNTRIES_SUFFIX)
    @Operation(summary = "查询国家列表",
            description = "返回启用的国家/地区（ISO2、名称、maxLevel 等）；默认不下发 iconBase64；"
                    + "keyword 按 ISO2 或名称前缀过滤。lang=local/en/zh 控制名称语言，缺省 local。")
    public Result<List<CountryVO>> countries(
            @Parameter(description = "语言偏好：local（本地名）/en（英文）/zh（中文），缺省 local", example = "zh")
            @RequestParam(required = false) String lang,
            @Parameter(description = "国家过滤关键词：ISO2 编码或名称前缀（可空）", example = "CN")
            @RequestParam(required = false) String keyword) {
        return Result.ok(geoService.listCountries(lang, keyword));
    }

    /**
     * 查询指定父节点的直属子级列表（级联下钻）。
     *
     * @param parentId 父节点 ID（必填，&gt;0）
     * @param lang     语言偏好（local/en/zh，可空）
     * @return 统一包装的子级区划列表
     */
    @GetMapping(GeoApiPaths.REGIONS_CHILDREN_SUFFIX)
    @Operation(summary = "查询直属子级区划",
            description = "级联下钻：按 parentId 返回直属子级列表（RegionVO），并标记 isLeaf；"
                    + "parentId 必填且 > 0；父节点不存在返回 REGION_NOT_FOUND；"
                    + "输入非法（缺失/≤0）返回 PARAM_INVALID。")
    public Result<List<RegionVO>> children(
            @Parameter(description = "父区划节点 ID（必填，>0）；国家级节点为国家下各省", example = "1")
            @RequestParam Long parentId,
            @Parameter(description = "语言偏好：local/en/zh，缺省 local", example = "zh")
            @RequestParam(required = false) String lang) {
        if (parentId == null || parentId <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return Result.ok(geoService.listChildren(parentId, lang));
    }

    /**
     * 按国家编码组装行政区划树。
     * <p>depth 可空，缺省为 3（国家→省→市），范围 1~5。
     * 国家级根 depth 封顶见 {@code platform.geo.cache.tree-country-max-depth}；
     * 行数上限见 {@code platform.geo.cache.tree-max-rows}。</p>
     *
     * @param countryCode 国家 ISO2 编码（必填）
     * @param rootId      可选根节点 ID；为空则从国家级节点开始
     * @param depth       可选深度限制（1~5），缺省 3
     * @param lang        语言偏好（local/en/zh，可空）
     * @return 统一包装的树根节点
     */
    @GetMapping(GeoApiPaths.REGIONS_TREE_SUFFIX)
    @Operation(summary = "查询行政区划树",
            description = "按国家编码组装 L1~L5 行政区划树；countryCode 必填（ISO2）；"
                    + "depth 缺省 3、有效范围 1~5，并被 tree-country-max-depth / tree-max-rows 配置封顶；"
                    + "rootId 可指定子树根（缺省从国家级开始）；lang=local/en/zh。"
                    + "国家编码非法返回 PARAM_INVALID，树超出配置上限返回业务错误。")
    public Result<RegionTreeVO> tree(
            @Parameter(description = "国家 ISO2 编码（必填，两位字母）", example = "CN")
            @RequestParam String countryCode,
            @Parameter(description = "子树根节点 ID（可空；为空从国家级节点开始）", example = "1")
            @RequestParam(required = false) Long rootId,
            @Parameter(description = "树深度 1~5（可空，缺省 3；受配置上限约束）", example = "3")
            @RequestParam(required = false) Integer depth,
            @Parameter(description = "语言偏好：local/en/zh，缺省 local", example = "zh")
            @RequestParam(required = false) String lang) {
        return Result.ok(geoService.getTree(countryCode, rootId, depth, lang));
    }

    /**
     * 按区划 ID 回显从国家到当前节点的有序祖先链。
     *
     * @param id   区划 ID
     * @param lang 语言偏好（local/en/zh，可空）
     * @return 统一包装的祖先链（国家→…→当前）
     */
    @GetMapping(GeoApiPaths.REGIONS_PATH_SUFFIX)
    @Operation(summary = "查询区划祖先链",
            description = "按区划 ID 返回从国家根到当前节点的有序祖先链（含 displayName），用于面包屑/路径回显；"
                    + "id 必填且 >0；不存在返回 REGION_NOT_FOUND。")
    public Result<List<RegionVO>> path(
            @Parameter(description = "区划节点 ID（必填，>0）", example = "20006493")
            @PathVariable Long id,
            @Parameter(description = "语言偏好：local/en/zh，缺省 local", example = "zh")
            @RequestParam(required = false) String lang) {
        if (id == null || id <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return Result.ok(geoService.getPath(id, lang));
    }

    /**
     * 按关键词搜索行政区划。
     * <p>countryCode 必填（ISO2）；关键词按前缀匹配（非前后模糊），长度≥2，禁止 %/_。</p>
     *
     * @param keyword     关键词（必填，最长 64）
     * @param countryCode 国家过滤（ISO2，必填）
     * @param level       可选层级过滤
     * @param limit       返回条数，默认 20，范围 1~100
     * @param lang        语言偏好（local/en/zh，可空）
     * @return 统一包装的搜索结果（含 fullPathName）
     */
    @GetMapping(GeoApiPaths.REGIONS_SEARCH_SUFFIX)
    @Operation(summary = "搜索行政区划",
            description = "按关键词前缀搜索区划（非前后模糊）：keyword 必填、长度 2~64、禁止 %/_ 通配符；"
                    + "countryCode 必填（ISO2）；前缀无结果时对 L2/L3 做整词兜底（如 ID Surabaya→Kota Surabaya、"
                    + "Jakarta Selatan→Kota Administrasi Jakarta Selatan）。level 可选（2~5）过滤层级；"
                    + "limit 1~100、缺省 20；返回含 fullPathName 祖先路径；非法参数返回 PARAM_INVALID。")
    public Result<List<RegionSearchVO>> search(
            @Parameter(description = "搜索关键词（必填，2~64 字符；前缀匹配，不能含 % 或 _）", example = "Surabaya")
            @RequestParam String keyword,
            @Parameter(description = "国家 ISO2 编码（必填）", example = "ID")
            @RequestParam String countryCode,
            @Parameter(description = "可选层级过滤：2=省/州、3=市/县、4=区/公社、5=街道/乡镇", example = "3")
            @RequestParam(required = false) Integer level,
            @Parameter(description = "返回条数上限 1~100（缺省 20）", example = "20")
            @RequestParam(required = false, defaultValue = "20") Integer limit,
            @Parameter(description = "语言偏好：local/en/zh，缺省 local", example = "zh")
            @RequestParam(required = false) String lang) {
        return Result.ok(geoService.search(keyword, countryCode, level, limit, lang));
    }
}
