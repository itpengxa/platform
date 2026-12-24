package com.caopan.platform.geo.admin.support;

import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.geo.mapper.GeoRegionIdSeqMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 区划 ID 分配器单测（GEO-004）：统一全局序列 level=0，缺失时按全表最大 ID+1 灌初值，避免跨层撞键。
 */
@ExtendWith(MockitoExtension.class)
class RegionIdAllocatorTest {

    @Mock
    private GeoRegionIdSeqMapper seqMapper;

    @InjectMocks
    private RegionIdAllocator allocator;

    @Test
    void allocate_usesGlobalSequenceRow() {
        when(seqMapper.bumpAndCapture(0)).thenReturn(1);
        when(seqMapper.lastInsertId()).thenReturn(600_000_701L);

        assertEquals(600_000_701L, allocator.allocate(3));
        verify(seqMapper).bumpAndCapture(0);
        verify(seqMapper, never()).nextGlobalFloor();
        verify(seqMapper, never()).upsertFloor(anyInt(), anyLong());
    }

    @Test
    void allocate_seedsGlobalFloorWhenMissing() {
        when(seqMapper.bumpAndCapture(0)).thenReturn(0, 1);
        when(seqMapper.nextGlobalFloor()).thenReturn(600_000_701L);
        when(seqMapper.lastInsertId()).thenReturn(600_000_701L);

        assertEquals(600_000_701L, allocator.allocate(4));
        verify(seqMapper).nextGlobalFloor();
        verify(seqMapper).upsertFloor(0, 600_000_701L);
    }

    @Test
    void allocate_invalidLevel_orMissingFloor() {
        BizException badLevel = assertThrows(BizException.class, () -> allocator.allocate(1));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), badLevel.getCode());
        assertThrows(BizException.class, () -> allocator.allocate(6));
        verify(seqMapper, never()).bumpAndCapture(anyInt());

        when(seqMapper.bumpAndCapture(0)).thenReturn(0);
        when(seqMapper.nextGlobalFloor()).thenReturn(null);
        BizException noFloor = assertThrows(BizException.class, () -> allocator.allocate(2));
        assertEquals(ErrorCode.SYSTEM_ERROR.getCode(), noFloor.getCode());
    }
}
