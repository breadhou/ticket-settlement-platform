package com.ticket.common.core.enums;

import lombok.Getter;

/**
 * Inventory stock bucket operation type (t_stock_log.op_type).
 */
@Getter
public enum StockOpType {

    FREEZE(1, "下单预扣锁定"),
    ROLLBACK(2, "关单取消回补"),
    CONFIRM(3, "支付出票核销");

    private final int code;
    private final String desc;

    StockOpType(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    public static StockOpType fromCode(int code) {
        for (StockOpType opType : values()) {
            if (opType.code == code) {
                return opType;
            }
        }
        throw new IllegalArgumentException("Unknown StockOpType code: " + code);
    }
}
