package com.ticket.common.core.enums;

import lombok.Getter;

/**
 * Order ticket item status (t_order_item.item_status).
 */
@Getter
public enum OrderItemStatus {

    PENDING_ISSUE(10, "待出票"),
    ISSUED(20, "已出票"),
    VOIDED(30, "已作废/退票");

    private final int code;
    private final String desc;

    OrderItemStatus(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    public static OrderItemStatus fromCode(int code) {
        for (OrderItemStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("Unknown OrderItemStatus code: " + code);
    }
}
