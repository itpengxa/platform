package com.caopan.platform.geo.admin.support;

import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.geo.mapper.GeoRegionIdSeqMapper;
import org.springframework.stereotype.Component;

/**
 * 区划 ID 分配器（GEO-002 / GEO-004 修正）。
 * <p>历史实现按 level 各自维护一段号段（L2=2 亿+、L3=3 亿+…），但实测 {@code geo_region}
 * 多套号段混用且跨层重叠（20M/30M/40M/500M/600M 段）；一旦序列行缺失，旧兜底
 * {@code MAX(id) WHERE level=?}+1 会与其它层已占用 ID 撞主键
 * （L3 兜底 600000166 已被 L4 占用、L4 兜底 600000492 已被 L2 占用）。</p>
 * <p>现统一为 {@code geo_region_id_seq} 的 <b>level=0 全局单序列</b>：每次取号在事务内
 * {@code UPDATE ... WHERE level=0} 行级锁自增，跨层级天然唯一；全局序列行缺失时按
 * {@code MAX(geo_region.id, geo_region_l5.id) + 1} 灌初值。{@code level=2~5} 旧行仅留档，不再参与分配。</p>
 * <p>调用方仍传入目标 level 仅做合法性校验（2~5）与审计；分配出的 ID 不再带层级语义，
 * 不要按 ID 推断层级（层级以 {@code level} 字段为准）。</p>
 */
@Component
public class RegionIdAllocator {

    /** 全局序列行（各层级共用；历史 2~5 行保留留档） */
    static final int GLOBAL_SEQ_LEVEL = 0;

    private final GeoRegionIdSeqMapper seqMapper;

    public RegionIdAllocator(GeoRegionIdSeqMapper seqMapper) {
        this.seqMapper = seqMapper;
    }

    /**
     * 为指定层级分配下一个全局唯一 ID（须在事务内调用，与 insert 同事务）。
     *
     * @param level 目标层级 2~5（仅校验；ID 由全局序列分配，不再按层分段）
     * @return 新 ID
     */
    public long allocate(int level) {
        if (level < 2 || level > 5) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        int updated = seqMapper.bumpAndCapture(GLOBAL_SEQ_LEVEL);
        if (updated <= 0) {
            seedGlobalFromMax();
            updated = seqMapper.bumpAndCapture(GLOBAL_SEQ_LEVEL);
        }
        if (updated <= 0) {
            throw new BizException(ErrorCode.SYSTEM_ERROR);
        }
        Long next = seqMapper.lastInsertId();
        if (next == null || next <= 0L) {
            throw new BizException(ErrorCode.SYSTEM_ERROR);
        }
        return next;
    }

    /**
     * 全局序列行缺失时按「两表最大 ID + 1」灌初值；不按 level 取 MAX，避免跨层撞键。
     */
    private void seedGlobalFromMax() {
        Long floor = seqMapper.nextGlobalFloor();
        if (floor == null || floor <= 0L) {
            throw new BizException(ErrorCode.SYSTEM_ERROR);
        }
        seqMapper.upsertFloor(GLOBAL_SEQ_LEVEL, floor);
    }
}
