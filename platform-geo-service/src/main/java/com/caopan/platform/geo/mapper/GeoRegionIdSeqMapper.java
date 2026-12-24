package com.caopan.platform.geo.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 区划 ID 号段序列 Mapper。
 */
@Mapper
public interface GeoRegionIdSeqMapper {

    /**
     * 原子取号：将 next_id 写入 LAST_INSERT_ID 后自增，返回刚分配的 ID。
     *
     * @return 影响行数（0 表示该 level 尚未初始化）
     */
    int bumpAndCapture(@Param("level") int level);

    Long lastInsertId();

    /**
     * 若不存在则插入；已存在则把 next_id 抬到不低于 floorNextId。
     */
    int upsertFloor(@Param("level") int level, @Param("floorNextId") long floorNextId);

    /**
     * 全局安全下界：跨越全表（geo_region + geo_region_l5）的最大 ID + 1。
     * <p>仅当 level=0 全局序列行缺失时用于 seed，保证新分配的 ID 不与任何层已占用 ID 冲突。</p>
     *
     * @return 全局下界（至少为 1）
     */
    Long nextGlobalFloor();
}
