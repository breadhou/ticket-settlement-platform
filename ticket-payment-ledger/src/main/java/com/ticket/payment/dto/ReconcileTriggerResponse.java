package com.ticket.payment.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Response payload for POST /api/v1/admin/reconcile/trigger (specs/02 section 3.4 interface 13).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReconcileTriggerResponse {

    private String batchNo;
    private String billDate;
    private Integer totalChecked;
    private Integer matchedCount;
    private Integer diffCount;
    private Integer autoFixedCount;
    private Integer manualCount;
}
