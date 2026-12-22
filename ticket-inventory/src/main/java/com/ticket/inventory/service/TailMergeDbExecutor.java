package com.ticket.inventory.service;

import com.ticket.inventory.entity.TicketStockBucketEntity;
import com.ticket.inventory.mapper.TicketStockBucketMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Separate transactional bean so TailMergeService invokes DB bucket merge through Spring AOP proxy.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TailMergeDbExecutor {

    private final TicketStockBucketMapper bucketMapper;

    @Transactional(rollbackFor = Exception.class)
    public int mergeBucketsToZeroInDb(Long tierId) {
        List<TicketStockBucketEntity> buckets = bucketMapper.selectByTierIdForUpdate(tierId);
        if (buckets == null || buckets.isEmpty()) {
            return 0;
        }

        int totalMoved = 0;
        for (TicketStockBucketEntity bucket : buckets) {
            if (bucket.getBucketNo() != null && bucket.getBucketNo() > 0) {
                int avail = bucket.getAvailableStock() == null ? 0 : bucket.getAvailableStock();
                if (avail > 0) {
                    int deducted = bucketMapper.deductAvailableForMerge(tierId, bucket.getBucketNo(), avail);
                    if (deducted != 1) {
                        throw new IllegalStateException(String.format(
                                "Concurrent DB modification during tail merge: tierId=%d, bucketNo=%d, amount=%d",
                                tierId, bucket.getBucketNo(), avail));
                    }
                    totalMoved += avail;
                }
            }
        }

        if (totalMoved > 0) {
            int added = bucketMapper.addAvailableForMerge(tierId, 0, totalMoved);
            if (added != 1) {
                throw new IllegalStateException(String.format(
                        "Failed to add merged stock to bucket 0: tierId=%d, amount=%d", tierId, totalMoved));
            }
        }
        return totalMoved;
    }
}
