package com.caopan.platform.geo.admin;

import com.caopan.platform.common.api.PageResult;
import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.geo.admin.support.RegionIdAllocator;
import com.caopan.platform.geo.entity.GeoRegion;
import com.caopan.platform.geo.mapper.GeoRegionMapper;
import com.caopan.platform.geo.service.support.GeoDataCache;
import com.caopan.platform.geo.service.support.PathUtil;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 区划主表管理（GEO-002）。
 */
@Service
public class GeoAdminService {

    private final GeoRegionMapper geoRegionMapper;
    private final RegionIdAllocator idAllocator;
    private final GeoDataCache geoDataCache;

    public GeoAdminService(
            GeoRegionMapper geoRegionMapper,
            RegionIdAllocator idAllocator,
            GeoDataCache geoDataCache) {
        this.geoRegionMapper = geoRegionMapper;
        this.idAllocator = idAllocator;
        this.geoDataCache = geoDataCache;
    }

    public PageResult<GeoRegionAdminVO> page(String countryCode, Long parentId, Integer level,
                                             String keyword, Integer status, String source,
                                             int pageNum, int pageSize) {
        int pn = Math.max(pageNum, 1);
        int ps = Math.min(Math.max(pageSize, 1), 100);
        String cc = normalizeCountry(countryCode);
        String kw = normalizeKeyword(keyword);
        String src = StringUtils.hasText(source) ? source.trim() : null;
        // 深分页保护：无筛选条件时限制最大可跳 offset，避免 300 万行全表 filesort/count 卡死
        boolean noFilter = !StringUtils.hasText(cc) && parentId == null && level == null
                && !StringUtils.hasText(kw) && status == null && !StringUtils.hasText(src);
        long total = geoRegionMapper.countAdminPage(cc, parentId, level, kw, status, src);
        int offset = (pn - 1) * ps;
        if (noFilter && offset > 20000) {
            pn = 20000 / ps + 1;
            offset = (pn - 1) * ps;
        }
        List<GeoRegion> rows = geoRegionMapper.pageAdmin(cc, parentId, level, kw, status, src,
                offset, ps);
        return PageResult.of(total, pn, ps, rows.stream().map(this::toVo).toList());
    }

    public GeoRegionAdminVO detail(Long id) {
        GeoRegion region = requireRegion(id);
        GeoRegionAdminVO vo = toVo(region);
        vo = new GeoRegionAdminVO(
                vo.id(), vo.parentId(), vo.countryCode(), vo.name(), vo.nameEn(), vo.nameCh(),
                vo.code(), vo.level(), vo.path(), vo.isLeaf(), vo.latitude(), vo.longitude(),
                vo.status(), vo.sort(), vo.source(), vo.createdAt(), vo.updatedAt(),
                buildPathNames(region));
        return vo;
    }

    @Transactional
    public GeoRegionAdminVO create(GeoRegionCreateRequest req) {
        GeoRegion parent = requireEnabledParent(req.parentId());
        // 主表仅 L1–L4；L5 在 geo_region_l5，走 /admin/geo/v1/regions-l5
        if (parent.getLevel() == null || parent.getLevel() >= 4) {
            throw new BizException(ErrorCode.PARENT_INVALID);
        }
        int level = parent.getLevel() + 1;
        String name = trimRequired(req.name(), "name");
        assertNoDuplicate(req.parentId(), name, trimOptional(req.nameEn()), null);

        LocalDateTime now = LocalDateTime.now();
        DuplicateKeyException lastDup = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            long newId = idAllocator.allocate(level);
            String path = parent.getPath() + newId + "/";

            GeoRegion row = new GeoRegion();
            row.setId(newId);
            row.setParentId(req.parentId());
            row.setCountryCode(parent.getCountryCode());
            row.setName(name);
            row.setNameEn(trimOptional(req.nameEn()));
            row.setNameCh(trimOptional(req.nameCh()));
            row.setCode(trimOptional(req.code()));
            row.setLevel(level);
            row.setRegionType(levelLabel(level));
            row.setPath(path);
            row.setIsLeaf(1);
            row.setLatitude(req.latitude());
            row.setLongitude(req.longitude());
            row.setSource("admin");
            row.setStatus(req.status() == null ? 1 : req.status());
            row.setSort(req.sort() == null ? 0 : req.sort());
            row.setCreatedAt(now);
            row.setUpdatedAt(now);
            try {
                geoRegionMapper.insert(row);
            } catch (DuplicateKeyException e) {
                lastDup = e;
                continue;
            }

            parent.setIsLeaf(0);
            parent.setUpdatedAt(now);
            geoRegionMapper.updateById(parent);

            geoDataCache.evictAfterMutation(newId, req.parentId(), parent.getCountryCode());
            return toVo(row);
        }
        throw lastDup != null ? lastDup : new BizException(ErrorCode.SYSTEM_ERROR);
    }

    @Transactional
    public void update(Long id, GeoRegionUpdateRequest req) {
        GeoRegion row = requireRegion(id);
        Long parentId = row.getParentId();
        String countryCode = row.getCountryCode();

        if (StringUtils.hasText(req.name())) {
            String name = req.name().trim();
            assertNoDuplicate(parentId, name, trimOptional(req.nameEn()), id);
            row.setName(name);
        }
        if (req.nameEn() != null) {
            row.setNameEn(trimOptional(req.nameEn()));
        }
        if (req.nameCh() != null) {
            row.setNameCh(trimOptional(req.nameCh()));
        }
        if (req.code() != null) {
            row.setCode(trimOptional(req.code()));
        }
        if (req.latitude() != null) {
            row.setLatitude(req.latitude());
        }
        if (req.longitude() != null) {
            row.setLongitude(req.longitude());
        }
        if (req.sort() != null) {
            row.setSort(req.sort());
        }
        if (req.status() != null) {
            row.setStatus(req.status());
        }
        row.setUpdatedAt(LocalDateTime.now());
        geoRegionMapper.updateById(row);
        geoDataCache.evictAfterMutation(id, parentId, countryCode);
    }

    @Transactional
    public void patchStatus(Long id, int status) {
        if (status != 0 && status != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        GeoRegion row = requireRegion(id);
        row.setStatus(status);
        row.setUpdatedAt(LocalDateTime.now());
        geoRegionMapper.updateById(row);
        geoDataCache.evictAfterMutation(id, row.getParentId(), row.getCountryCode());
    }

    private GeoRegion requireRegion(Long id) {
        GeoRegion row = geoRegionMapper.findByIdAnyStatus(id);
        if (row == null) {
            throw new BizException(ErrorCode.REGION_NOT_FOUND);
        }
        return row;
    }

    private GeoRegion requireEnabledParent(Long parentId) {
        if (parentId == null || parentId <= 0) {
            throw new BizException(ErrorCode.PARENT_INVALID);
        }
        GeoRegion parent = geoRegionMapper.findEnabledById(parentId);
        if (parent == null) {
            throw new BizException(ErrorCode.PARENT_INVALID);
        }
        return parent;
    }

    private void assertNoDuplicate(Long parentId, String name, String nameEn, Long excludeId) {
        long cnt = geoRegionMapper.countSameNameUnderParent(parentId, name, nameEn, excludeId);
        if (cnt > 0) {
            throw new BizException(ErrorCode.REGION_DUPLICATE);
        }
    }

    private String buildPathNames(GeoRegion region) {
        List<Long> ids = PathUtil.parsePathIds(region.getPath());
        if (ids.isEmpty()) {
            return region.getName();
        }
        List<GeoRegion> chain = geoRegionMapper.listByIds(ids);
        Map<Long, String> nameMap = chain.stream()
                .collect(Collectors.toMap(GeoRegion::getId, GeoRegion::getName, (a, b) -> a));
        List<String> names = new ArrayList<>();
        for (Long pid : ids) {
            String n = nameMap.get(pid);
            if (StringUtils.hasText(n)) {
                names.add(n);
            }
        }
        return String.join(" / ", names);
    }

    private GeoRegionAdminVO toVo(GeoRegion r) {
        return new GeoRegionAdminVO(
                r.getId(), r.getParentId(), r.getCountryCode(),
                r.getName(), r.getNameEn(), r.getNameCh(), r.getCode(),
                r.getLevel(), r.getPath(), r.getIsLeaf(),
                r.getLatitude(), r.getLongitude(),
                r.getStatus(), r.getSort(), r.getSource(),
                r.getCreatedAt(), r.getUpdatedAt(), null);
    }

    private static String normalizeCountry(String countryCode) {
        if (!StringUtils.hasText(countryCode)) {
            return null;
        }
        return countryCode.trim().toUpperCase();
    }

    private static String normalizeKeyword(String keyword) {
        if (!StringUtils.hasText(keyword)) {
            return null;
        }
        String kw = keyword.trim();
        if (kw.contains("%") || kw.contains("_")) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return kw;
    }

    private static String trimRequired(String s, String field) {
        if (!StringUtils.hasText(s)) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return s.trim();
    }

    private static String trimOptional(String s) {
        return StringUtils.hasText(s) ? s.trim() : null;
    }

    private static String levelLabel(int level) {
        return switch (level) {
            case 1 -> "country";
            case 2 -> "province";
            case 3 -> "city";
            case 4 -> "district";
            case 5 -> "street";
            default -> "region";
        };
    }

    @Schema(description = "管理端区划信息（分页元素、详情与新建返回；主表 L1–L4）")
    public record GeoRegionAdminVO(
            @Schema(description = "区划 ID（主键；层级以 level 字段为准，不按 ID 段推断）", example = "20006493")
            Long id,
            @Schema(description = "父节点区划 ID，国家节点为 0", example = "20000001")
            Long parentId,
            @Schema(description = "所属国家 ISO2 代码（大写）", example = "CN")
            String countryCode,
            @Schema(description = "区划名称（本地/缺省展示名）", example = "北京市")
            String name,
            @Schema(description = "英文名称", example = "Beijing")
            String nameEn,
            @Schema(description = "中文名称", example = "北京市")
            String nameCh,
            @Schema(description = "行政区划编码（如国标码）", example = "110000")
            String code,
            @Schema(description = "层级：1 国家、2 省/州、3 城市、4 区县（L5 街镇见 regions-l5 接口）", example = "3")
            Integer level,
            @Schema(description = "物化路径（以 / 开头和结尾的 ID 链，末位为当前节点 ID）", example = "/1/20000001/20006493/")
            String path,
            @Schema(description = "是否末级节点：1 是（无子节点），0 否", example = "0")
            Integer isLeaf,
            @Schema(description = "纬度（WGS84，十进制度；可为空）", example = "39.904200")
            BigDecimal latitude,
            @Schema(description = "经度（WGS84，十进制度；可为空）", example = "116.407400")
            BigDecimal longitude,
            @Schema(description = "状态：1 启用，0 停用", example = "1")
            Integer status,
            @Schema(description = "排序值（升序，越小越靠前，默认 0）", example = "0")
            Integer sort,
            @Schema(description = "数据来源/溯源标识（如 admin 管理端创建、user_report 缺省上报自动创建、GADM/OSM 等导入源）", example = "admin")
            String source,
            @Schema(description = "创建时间", example = "2026-01-15T10:30:00")
            LocalDateTime createdAt,
            @Schema(description = "更新时间", example = "2026-01-16T09:15:00")
            LocalDateTime updatedAt,
            @Schema(description = "完整路径名称（按 path 解析祖先链名称并以 \" / \" 拼接；分页列表与新建接口返回 null，详情接口返回）", example = "中国 / 北京市 / 北京市")
            String fullPathName) {
    }

    @Schema(description = "新建区划请求（写入主表 geo_region，层级由父节点自动推导）")
    public record GeoRegionCreateRequest(
            @Schema(description = "父节点区划 ID（必填；须为启用状态的 L1–L3 节点，新建层级为父级 + 1；L5 街镇请使用 /admin/geo/v1/regions-l5 接口）", example = "20000001", requiredMode = Schema.RequiredMode.REQUIRED)
            Long parentId,
            @Schema(description = "区划名称（必填；同一父节点下 name/nameEn 不可与已有记录重复）", example = "朝阳区", requiredMode = Schema.RequiredMode.REQUIRED)
            String name,
            @Schema(description = "英文名称（可选；提供后参与同级查重）", example = "Chaoyang")
            String nameEn,
            @Schema(description = "中文名称（可选）", example = "朝阳区")
            String nameCh,
            @Schema(description = "行政区划编码（可选）", example = "110105")
            String code,
            @Schema(description = "纬度（可选，WGS84 十进制度）", example = "39.921900")
            BigDecimal latitude,
            @Schema(description = "经度（可选，WGS84 十进制度）", example = "116.443100")
            BigDecimal longitude,
            @Schema(description = "排序值（可选，默认 0，越小越靠前）", example = "0")
            Integer sort,
            @Schema(description = "状态（可选，默认 1）：1 启用，0 停用", example = "1")
            Integer status) {
    }

    @Schema(description = "更新区划请求（按字段增量更新，未传或为 null 的字段保持不变）")
    public record GeoRegionUpdateRequest(
            @Schema(description = "区划名称（可选；传非空值才更新，空白值忽略；更新时校验同级重名）", example = "朝阳区")
            String name,
            @Schema(description = "英文名称（可选；非空时更新，传 null 或空字符串保持原值不变）", example = "Chaoyang")
            String nameEn,
            @Schema(description = "中文名称（可选；非空时更新，传 null 或空字符串保持原值不变）", example = "朝阳区")
            String nameCh,
            @Schema(description = "行政区划编码（可选；非空时更新，传 null 或空字符串保持原值不变）", example = "110105")
            String code,
            @Schema(description = "纬度（可选；传 null 不修改，WGS84 十进制度）", example = "39.921900")
            BigDecimal latitude,
            @Schema(description = "经度（可选；传 null 不修改，WGS84 十进制度）", example = "116.443100")
            BigDecimal longitude,
            @Schema(description = "排序值（可选；传 null 不修改，越小越靠前）", example = "0")
            Integer sort,
            @Schema(description = "状态（可选；传 null 不修改）：1 启用，0 停用", example = "1")
            Integer status) {
    }
}
