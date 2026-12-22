package com.ticket.common.core.enums;

import lombok.Getter;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Transactional Outbox message delivery status (t_outbox_message.status).
 */
@Getter
public enum OutboxStatus {

    PENDING(0, "待发送"),
    SENT(1, "已发送"),
    DEAD(2, "超过最大重试死信");

    private static final Map<OutboxStatus, Set<OutboxStatus>> TRANSITIONS = new EnumMap<>(OutboxStatus.class);

    static {
        TRANSITIONS.put(PENDING, EnumSet.of(SENT, DEAD));
        TRANSITIONS.put(SENT, EnumSet.noneOf(OutboxStatus.class));
        TRANSITIONS.put(DEAD, EnumSet.of(PENDING));
    }

    private final int code;
    private final String desc;

    OutboxStatus(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    public boolean canTransitionTo(OutboxStatus target) {
        if (target == null) {
            return false;
        }
        return TRANSITIONS.getOrDefault(this, EnumSet.noneOf(OutboxStatus.class)).contains(target);
    }

    public static OutboxStatus fromCode(int code) {
        for (OutboxStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("Unknown OutboxStatus code: " + code);
    }
}
