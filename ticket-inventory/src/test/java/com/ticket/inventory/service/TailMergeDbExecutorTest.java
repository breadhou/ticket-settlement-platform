package com.ticket.inventory.service;

import com.ticket.inventory.entity.TicketStockBucketEntity;
import com.ticket.inventory.mapper.TicketStockBucketMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TailMergeDbExecutorTest {

    @Mock
    private TicketStockBucketMapper bucketMapper;

    @Test
    void mergesAvailableStockIntoBucketZeroConservingTotal() {
        List<TicketStockBucketEntity> buckets = List.of(
                TicketStockBucketEntity.builder().tierId(2001L).bucketNo(0).availableStock(5).build(),
                TicketStockBucketEntity.builder().tierId(2001L).bucketNo(1).availableStock(3).build(),
                TicketStockBucketEntity.builder().tierId(2001L).bucketNo(2).availableStock(0).build(),
                TicketStockBucketEntity.builder().tierId(2001L).bucketNo(3).availableStock(7).build()
        );
        when(bucketMapper.selectByTierIdForUpdate(2001L)).thenReturn(buckets);
        when(bucketMapper.deductAvailableForMerge(2001L, 1, 3)).thenReturn(1);
        when(bucketMapper.deductAvailableForMerge(2001L, 3, 7)).thenReturn(1);
        when(bucketMapper.addAvailableForMerge(2001L, 0, 10)).thenReturn(1);

        TailMergeDbExecutor executor = new TailMergeDbExecutor(bucketMapper);
        int moved = executor.mergeBucketsToZeroInDb(2001L);

        assertEquals(10, moved);
        verify(bucketMapper).deductAvailableForMerge(2001L, 1, 3);
        verify(bucketMapper, never()).deductAvailableForMerge(eq(2001L), eq(2), anyInt());
        verify(bucketMapper).deductAvailableForMerge(2001L, 3, 7);
        verify(bucketMapper).addAvailableForMerge(2001L, 0, 10);
    }
}
