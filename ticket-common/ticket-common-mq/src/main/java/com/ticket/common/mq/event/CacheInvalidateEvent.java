package com.ticket.common.mq.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * Broadcast event for TOPIC_CACHE_INVALIDATE to evict Caffeine local cache on all ticket-inventory nodes.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CacheInvalidateEvent implements Serializable {

    private Long eventId;
    private String reason;
    private String traceId;
    private Long timestamp;
}
