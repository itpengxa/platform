package com.caopan.platform.geo.admin;

import com.caopan.platform.common.api.PageResult;
import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.geo.admin.support.RegionIdAllocator;
import com.caopan.platform.geo.entity.GeoRegion;
import com.caopan.platform.geo.entity.GeoRegionL5;
import com.caopan.platform.geo.mapper.GeoRegionL5Mapper;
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
 * L5 街/镇管理（表 geo_region_l5）。
 * <p>父节点必须是主表 {@code geo_region} 的 L4；街道级数据不入主表。</p>
 */
@Service
public class GeoRegionL5AdminService {

    private final GeoRegionL5Mapper geoRegionL5Mapper;
    private final GeoRegionMapper geoRegionMapper;
    private final RegionIdAllocator idAllocator;
    private final GeoDataCache geoDataCache;

    public GeoRegionL5AdminService(
            GeoRegionL5Mapper geoRegionL5Mapper,
            GeoRegionMapper geoRegionMapper,
            RegionIdAllocator idAllocator,
            GeoDataCache geoDataCache) {
        this.geoRegionL5Mapper = geoRegionL5Mapper;
        this.geoRegionMapper = geoRegionMapper;
        this.idAllocator = idAllocator;
        this.geoDataCache = geoDataCache;
    }

    public PageResult<GeoRegionL5AdminVO> page(String countryCode, Long parentId,
                                               String keyword, Integer status, String source,
                                               int pageNum, int pageSize) {
        int pn = Math.max(pageNum, 1);
        int ps = Math.min(Math.max(pageSize, 1), 100);
        String cc = normalizeCountry(countryCode);
        String kw = normalizeKeyword(keyword);
        String src = StringUtils.hasText(source) ? source.trim() : null;
        boolean noFilter = !StringUtils.hasText(cc) && parentId == null
                && !StringUtils.hasText(kw) && status == null && !StringUtils.hasText(src);
        long total = geoRegionL5Mapper.countAdminPage(cc, parentId, kw, status, src);
        int offset = (pn - 1) * ps;
        if (noFilter && offset > 20000) {
            pn = 20000 / ps + 1;
            offset = (pn - 1) * ps;
        }
        List<GeoRegionL5> rows = geoRegionL5Mapper.pageAdmin(cc, parentId, kw, status, src, offset, ps);
        return PageResult.of(total, pn, ps, rows.stream().map(this::toVo).toList());
    }

    public GeoRegionL5AdminVO detail(Long id) {
        GeoRegionL5 region = requireRegion(id);
        GeoRegionL5AdminVO vo = toVo(region);
        return new GeoRegionL5AdminVO(
                vo.id(), vo.parentId(), vo.countryCode(), vo.name(), vo.nameEn(), vo.nameCh(),
                vo.code(), vo.level(), vo.path(), vo.isLeaf(), vo.latitude(), vo.longitude(),
                vo.status(), vo.sort(), vo.source(), vo.createdAt(), vo.updatedAt(),
                buildPathNames(region));
    }

    @Transactional
    public GeoRegionL5AdminVO create(GeoRegionL5CreateRequest req) {
        GeoRegion parent = requireL4Parent(req.parentId());
        String name = trimRequired(req.name(), "name");
        assertNoDuplicate(req.parentId(), name, trimOptional(req.nameEn()), null);

        LocalDateTime now = LocalDateTime.now();
        DuplicateKeyException lastDup = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            long newId = idAllocator.allocate(5);
            String path = parent.getPath() + newId + "/";

            GeoRegionL5 row = new GeoRegionL5();
            row.setId(newId);
            row.setParentId(req.parentId());
            row.setCountryCode(parent.getCountryCode());
            row.setName(name);
            row.setNameEn(trimOptional(req.nameEn()));
            row.setNameCh(trimOptional(req.nameCh()));
            row.setCode(trimOptional(req.code()));
            row.setLevel(5);
            row.setRegionType("street");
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
                geoRegionL5Mapper.insert(row);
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
    public void update(Long id, GeoRegionL5UpdateRequest req) {
        GeoRegionL5 row = requireRegion(id);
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
        geoRegionL5Mapper.updateById(row);
        geoDataCache.evictAfterMutation(id, parentId, countryCode);
    }

    @Transactional
    public void patchStatus(Long id, int status) {
        if (status != 0 && status != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        GeoRegionL5 row = requireRegion(id);
        row.setStatus(status);
        row.setUpdatedAt(LocalDateTime.now());
        geoRegionL5Mapper.updateById(row);
        geoDataCache.evictAfterMutation(id, row.getParentId(), row.getCountryCode());
    }

    private GeoRegionL5 requireRegion(Long id) {
        GeoRegionL5 row = geoRegionL5Mapper.findByIdAnyStatus(id);
        if (row == null) {
            throw new BizException(ErrorCode.REGION_NOT_FOUND);
        }
        return row;
    }

    private GeoRegion requireL4Parent(Long parentId) {
        if (parentId == null || parentId <= 0) {
            throw new BizException(ErrorCode.PARENT_INVALID);
        }
        GeoRegion parent = geoRegionMapper.findEnabledById(parentId);
        if (parent == null || parent.getLevel() == null || parent.getLevel() != 4) {
            throw new BizException(ErrorCode.PARENT_INVALID);
        }
        return parent;
    }

    private void assertNoDuplicate(Long parentId, String name, String nameEn, Long excludeId) {
        long cnt = geoRegionL5Mapper.countSameNameUnderParent(parentId, name, nameEn, excludeId);
        if (cnt > 0) {
            throw new BizException(ErrorCode.REGION_DUPLICATE);
        }
    }

    private String buildPathNames(GeoRegionL5 region) {
        List<Long> ids = PathUtil.parsePathIds(region.getPath());
        if (ids.isEmpty()) {
            return region.getName();
        }
        // path 前缀为 L1–L4（主表），末位为 L5 自身
        List<Long> ancestorIds = ids.stream().filter(id -> !id.equals(region.getId())).toList();
        Map<Long, String> nameMap = ancestorIds.isEmpty()
                ? Map.of()
                : geoRegionMapper.listByIds(ancestorIds).stream()
                .collect(Collectors.toMap(GeoRegion::getId, GeoRegion::getName, (a, b) -> a));
        List<String> names = new ArrayList<>();
        for (Long pid : ids) {
            if (pid.equals(region.getId())) {
                if (StringUtils.hasText(region.getName())) {
                    names.add(region.getName());
                }
                continue;
            }
            String n = nameMap.get(pid);
            if (StringUtils.hasText(n)) {
                names.add(n);
            }
        }
        return String.join(" / ", names);
    }

    private GeoRegionL5AdminVO toVo(GeoRegionL5 r) {
        return new GeoRegionL5AdminVO(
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

    @Schema(description = "管理端 L5 街/镇区划信息（分页元素、详情与新建返回；表 geo_region_l5）")
    public record GeoRegionL5AdminVO(
            @Schema(description = "L5 街/镇区划 ID（主键，来自全局序列）", example = "50000001")
            Long id,
            @Schema(description = "父节点区划 ID（指向 geo_region 主表中的 L4 区县节点）", example = "40000001")
            Long parentId,
            @Schema(description = "所属国家 ISO2 代码（大写）", example = "CN")
            String countryCode,
            @Schema(description = "街/镇名称（本地/缺省展示名）", example = "三里屯街道")
            String name,
            @Schema(description = "英文名称", example = "Sanlitun Subdistrict")
            String nameEn,
            @Schema(description = "中文名称", example = "三里屯街道")
            String nameCh,
            @Schema(description = "行政编码（可为空）", example = "110105001")
            String code,
            @Schema(description = "层级，固定为 5（街/镇）", example = "5")
            Integer level,
            @Schema(description = "物化路径（以 / 开头和结尾的 ID 链，末位为当前 L5 节点 ID；新建时由父节点 path 追加当前 ID）", example = "/1/20000001/30000001/40000001/50000001/")
            String path,
            @Schema(description = "是否末级节点：1 是（无子节点），0 否", example = "1")
            Integer isLeaf,
            @Schema(description = "纬度（WGS84，十进制度；可为空）", example = "39.933800")
            BigDecimal latitude,
            @Schema(description = "经度（WGS84，十进制度；可为空）", example = "116.455100")
            BigDecimal longitude,
            @Schema(description = "状态：1 启用，0 停用", example = "1")
            Integer status,
            @Schema(description = "排序值（升序，越小越靠前，默认 0）", example = "0")
            Integer sort,
            @Schema(description = "数据来源/溯源标识（如 admin 管理端创建、user_report 缺省上报自动创建、OSM 等导入源）", example = "admin")
            String source,
            @Schema(description = "创建时间", example = "2026-01-15T10:30:00")
            LocalDateTime createdAt,
            @Schema(description = "更新时间", example = "2026-01-16T09:15:00")
            LocalDateTime updatedAt,
            @Schema(description = "完整路径名称（按 path 解析祖先链名称并拼接当前节点，以 \" / \" 分隔；分页列表与新建接口返回 null，详情接口返回）", example = "中国 / 北京市 / 北京市 / 朝阳区 / 三里屯街道")
            String fullPathName) {
    }

    @Schema(description = "新建 L5 街/镇请求（写入 geo_region_l5，父节点须为 L4 区县）")
    public record GeoRegionL5CreateRequest(
            @Schema(description = "父节点区划 ID（必填；必须是启用状态的 L4 区县节点）", example = "40000001", requiredMode = Schema.RequiredMode.REQUIRED)
            Long parentId,
            @Schema(description = "街/镇名称（必填；同一父节点下 name/nameEn 不可与已有记录重复）", example = "三里屯街道", requiredMode = Schema.RequiredMode.REQUIRED)
            String name,
            @Schema(description = "英文名称（可选；提供后参与同级查重）", example = "Sanlitun Subdistrict")
            String nameEn,
            @Schema(description = "中文名称（可选）", example = "三里屯街道")
            String nameCh,
            @Schema(description = "行政编码（可选）", example = "110105001")
            String code,
            @Schema(description = "纬度（可选，WGS84 十进制度）", example = "39.933800")
            BigDecimal latitude,
            @Schema(description = "经度（可选，WGS84 十进制度）", example = "116.455100")
            BigDecimal longitude,
            @Schema(description = "排序值（可选，默认 0，越小越靠前）", example = "0")
            Integer sort,
            @Schema(description = "状态（可选，默认 1）：1 启用，0 停用", example = "1")
            Integer status) {
    }

    @Schema(description = "更新 L5 街/镇请求（按字段增量更新，未传或为 null 的字段保持不变）")
    public record GeoRegionL5UpdateRequest(
            @Schema(description = "街/镇名称（可选；传非空值才更新，空白值忽略；更新时校验同级重名）", example = "三里屯街道")
            String name,
            @Schema(description = "英文名称（可选；非空时更新，传 null 或空字符串保持原值不变）", example = "Sanlitun Subdistrict")
            String nameEn,
            @Schema(description = "中文名称（可选；非空时更新，传 null 或空字符串保持原值不变）", example = "三里屯街道")
            String nameCh,
            @Schema(description = "行政编码（可选；非空时更新，传 null 或空字符串保持原值不变）", example = "110105001")
            String code,
            @Schema(description = "纬度（可选；传 null 不修改，WGS84 十进制度）", example = "39.933800")
            BigDecimal latitude,
            @Schema(description = "经度（可选；传 null 不修改，WGS84 十进制度）", example = "116.455100")
            BigDecimal longitude,
            @Schema(description = "排序值（可选；传 null 不修改，越小越靠前）", example = "0")
            Integer sort,
            @Schema(description = "状态（可选；传 null 不修改）：1 启用，0 停用", example = "1")
            Integer status) {
    }
}
