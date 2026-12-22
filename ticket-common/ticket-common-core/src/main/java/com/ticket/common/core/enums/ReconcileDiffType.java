package com.ticket.common.core.enums;

import lombok.Getter;

/**
 * Financial reconciliation difference type (t_reconcile_diff.diff_type).
 */
@Getter
public enum ReconcileDiffType {

    CHANNEL_MORE("长款掉单：渠道已扣款，本地支付单仍待支付或缺失", true),
    CONFLICT_UNREFUNDED("状态冲突未闭环：渠道已收款，订单已关单但无有效退款单", true),
    LOCAL_MORE("短款：本地已支付成功，渠道账单无对应记录", false),
    AMOUNT_DIFF("金额不符：渠道交易金额与本地支付单金额不一致", false);

    private final String desc;
    private final boolean autoFixable;

    ReconcileDiffType(String desc, boolean autoFixable) {
        this.desc = desc;
        this.autoFixable = autoFixable;
    }

    public static ReconcileDiffType fromCode(String code) {
        for (ReconcileDiffType type : values()) {
            if (type.name().equals(code)) {
                return type;
            }
        }
        throw new IllegalArgumentException("Unknown ReconcileDiffType: " + code);
    }
}
