package com.ticket.common.core.enums;

import lombok.Getter;

/**
 * Event lifecycle status (t_event.status).
 */
@Getter
public enum EventStatus {

    DRAFT(0, "草稿"),
    WARMED_UP(1, "待开票(已预热)"),
    ON_SALE(2, "售票中"),
    ENDED(3, "已结束");

    private final int code;
    private final String desc;

    EventStatus(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    public static EventStatus fromCode(int code) {
        for (EventStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("Unknown EventStatus code: " + code);
    }
}
