package com.ticket.common.core.enums;

import lombok.Getter;

/**
 * Refund reason dictionary (t_refund_order.refund_reason).
 */
@Getter
public enum RefundReason {

    USER_APPLY("用户主动申请退票"),
    LATE_PAY_CONFLICT("关单后延迟支付并发冲突自动冲正"),
    RECONCILE_FIX("资金对账引擎差异自动补退");

    private final String desc;

    RefundReason(String desc) {
        this.desc = desc;
    }
}
