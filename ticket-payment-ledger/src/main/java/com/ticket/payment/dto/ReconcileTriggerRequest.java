package com.ticket.payment.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Optional JSON body for POST /api/v1/admin/reconcile/trigger.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReconcileTriggerRequest {

    /**
     * Target bill date in yyyy-MM-dd format. Defaults to today if omitted.
     */
    private String billDate;
}
