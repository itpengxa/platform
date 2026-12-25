package com.caopan.platform.geo.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.caopan.platform.geo.entity.GeoPostalCode;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 邮政编码 Mapper（GEO-003 / platform-geo-service）。
 * <p>查询入口均带 {@code status = 1} 与国家维度；城市名查询使用归一化键
 * （city_name_norm 前缀匹配 + province_name_norm 精确匹配），支持一城多码。</p>
 */
@Mapper
public interface GeoPostalCodeMapper extends BaseMapper<GeoPostalCode> {

    /**
     * 按国家 + 归一化城市名查询邮编。
     * <p>匹配优先级：城市精确 → 备选键精确（如去掉尾部 city）→ 城市前缀 →
     * 省级名精确（城市名输入为省/直辖市时返回该省下邮编）→ 备选键省级精确。</p>
     * <p>{@code admin2Ranking=true}（IN/ID）：优先 admin2 精确（Kota Bandung/Kota Denpasar/Mumbai 等），
     * 其次省名精确（Delhi/Bali/Jakarta 等），再城市名精确/前缀（地方/邮局名）；结果按邮编升序。
     * 其他国家保持原排序。</p>
     *
     * @param countryCode   国家 ISO2（大写）
     * @param cityNorm      归一化主键
     * @param cityAlt       归一化备选键（可空，如 "ho chi minh city" → "hochiminh"）
     * @param admin2Ranking 是否启用 admin2 优先排序（IN/ID）
     * @param limit         条数上限
     * @return 邮编列表
     */
    List<GeoPostalCode> searchByCity(@Param("countryCode") String countryCode,
                                     @Param("cityNorm") String cityNorm,
                                     @Param("cityAlt") String cityAlt,
                                     @Param("admin2Ranking") boolean admin2Ranking,
                                     @Param("limit") int limit);

    /**
     * 按国家 + 省级归一化名查询该省下邮编（按 province_name_norm 前缀/精确匹配，
     * 供非 VN 的 L2 节点回退使用；与城市名查询分离，避免省名与同名城市混淆）。
     *
     * @param countryCode  国家 ISO2（大写）
     * @param provinceNorm 归一化省名
     * @param limit        条数上限
     * @return 邮编列表
     */
    List<GeoPostalCode> listByProvinceName(@Param("countryCode") String countryCode,
                                           @Param("provinceNorm") String provinceNorm,
                                           @Param("limit") int limit);

    /**
     * 按省级名包含匹配（词内兜底，如 DE 区划 "Berlin" ↔ 邮编省名 "Land Berlin"）；
     * 仅用于 L2 区划查询在前缀/子树未命中时的最后回退。
     */
    List<GeoPostalCode> listByProvinceNameContains(@Param("countryCode") String countryCode,
                                                   @Param("provinceNorm") String provinceNorm,
                                                   @Param("limit") int limit);

    /**
     * 按省级区划节点查询该省下邮编（VN 为 L2）。
     *
     * @param provinceRegionId 省级区划节点 ID
     * @param limit            条数上限
     * @return 邮编列表
     */
    List<GeoPostalCode> listByProvinceRegion(@Param("provinceRegionId") Long provinceRegionId,
                                             @Param("limit") int limit);

    /**
     * 按基层区划节点查询邮编（VN 为 L3 坊/社）。
     *
     * @param regionId 区划节点 ID
     * @param limit    条数上限
     * @return 邮编列表
     */
    List<GeoPostalCode> listByRegion(@Param("regionId") Long regionId,
                                     @Param("limit") int limit);

    /**
     * 按区划子树聚合查询邮编（GEO-004 补全口径）：返回 region_id 落在给定 path 前缀子树内的全部邮编行。
     *
     * @param pathPrefix 区划节点 path（如 /31/20006235/30155764/，须以 / 结尾）
     * @param limit      条数上限
     * @return 子树内邮编行
     */
    List<GeoPostalCode> listByRegionSubtree(@Param("pathPrefix") String pathPrefix,
                                            @Param("limit") int limit);

    /**
     * 按国家查询邮编（L1 节点 / 仅国家维度，截断至 limit）。
     *
     * @param countryCode 国家 ISO2（大写）
     * @param limit       条数上限
     * @return 邮编列表
     */
    List<GeoPostalCode> listByCountry(@Param("countryCode") String countryCode,
                                      @Param("limit") int limit);
}
