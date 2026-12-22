package com.ticket.common.core.enums;

import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import lombok.Getter;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Order state machine (t_order.status).
 * Frozen in specs/01-domain-state-machines.md.
 *
 * CRITICAL INVARIANT: CLOSED(50) and CANCELLED(40) MUST NEVER transition back to PAID(20) or ISSUED(30).
 * Delayed payment success on a closed/cancelled order MUST transition to REFUND_PENDING(60)
 * (or directly to REFUNDED(70) upon TOPIC_REFUND_SUCCESS from unilateral payment reversal / reconcile fix).
 */
@Getter
public enum OrderStatus {

    UNPAID(10, "待支付"),
    PAID(20, "已支付待出票"),
    ISSUED(30, "已出票"),
    CANCELLED(40, "用户取消"),
    CLOSED(50, "超时关单"),
    REFUND_PENDING(60, "待退款"),
    REFUNDED(70, "已退款");

    private static final Map<OrderStatus, Set<OrderStatus>> TRANSITIONS = new EnumMap<>(OrderStatus.class);

    static {
        TRANSITIONS.put(UNPAID, EnumSet.of(PAID, CANCELLED, CLOSED));
        TRANSITIONS.put(PAID, EnumSet.of(ISSUED, REFUND_PENDING));
        TRANSITIONS.put(CANCELLED, EnumSet.of(REFUND_PENDING, REFUNDED));
        TRANSITIONS.put(CLOSED, EnumSet.of(REFUND_PENDING, REFUNDED));
        TRANSITIONS.put(REFUND_PENDING, EnumSet.of(REFUNDED));
        TRANSITIONS.put(ISSUED, EnumSet.noneOf(OrderStatus.class));
        TRANSITIONS.put(REFUNDED, EnumSet.noneOf(OrderStatus.class));
    }

    private final int code;
    private final String desc;

    OrderStatus(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    public boolean canTransitionTo(OrderStatus target) {
        if (target == null) {
            return false;
        }
        return TRANSITIONS.getOrDefault(this, EnumSet.noneOf(OrderStatus.class)).contains(target);
    }

    public void assertCanTransitionTo(OrderStatus target) {
        if (!canTransitionTo(target)) {
            throw new BizException(
                    ErrorCode.ORDER_STATUS_ILLEGAL,
                    String.format("非法订单状态流转: %s(%d) -> %s(%s)",
                            this.name(), this.code,
                            target == null ? "NULL" : target.name(),
                            target == null ? "null" : target.code));
        }
    }

    public boolean isTerminal() {
        return this == ISSUED || this == REFUNDED;
    }

    public boolean isClosedOrCancelled() {
        return this == CLOSED || this == CANCELLED;
    }

    public static OrderStatus fromCode(int code) {
        for (OrderStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("Unknown OrderStatus code: " + code);
    }
}
