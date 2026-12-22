package com.ticket.order.dto;

import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.redis.lua.BucketDeductResult;
import lombok.Builder;
import lombok.Data;

/**
 * Mutable transaction execution context passed as RocketMQ sendMessageInTransaction arg.
 * Carries probing parameters into executeLocalTransaction and passes back the true hitBucket
 * (especially when cross-bucket borrowing hits bucket i > 0) or failure reason.
 */
@Data
@Builder
public class GrabTxContext {

    private Long eventId;
    private Long tierId;
    private Long userId;
    private String orderNo;
    private String idempotencyKey;
    private Integer ticketCount;
    private Integer startBucket;
    private Integer bucketCount;
    private boolean mergedMode;
    private String traceId;

    // Populated by OrderCreateTransactionListener.executeLocalTransaction
    private volatile Integer hitBucket;
    private volatile BucketDeductResult deductResult;
    private volatile ErrorCode failureErrorCode;
}
