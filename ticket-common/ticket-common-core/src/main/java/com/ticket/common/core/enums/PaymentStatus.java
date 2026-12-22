package com.ticket.common.core.enums;

import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import lombok.Getter;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Payment order state machine (t_payment_order.status).
 * Frozen in specs/01-domain-state-machines.md.
 */
@Getter
public enum PaymentStatus {

    PAY_INIT(10, "待支付"),
    PAY_SUCCESS(20, "支付成功"),
    PAY_CLOSED(30, "支付关闭"),
    PAY_REFUNDING(40, "退款处理中"),
    PAY_REFUNDED(50, "已全额退款");

    private static final Map<PaymentStatus, Set<PaymentStatus>> TRANSITIONS = new EnumMap<>(PaymentStatus.class);

    static {
        TRANSITIONS.put(PAY_INIT, EnumSet.of(PAY_SUCCESS, PAY_CLOSED));
        TRANSITIONS.put(PAY_SUCCESS, EnumSet.of(PAY_REFUNDING));
        TRANSITIONS.put(PAY_CLOSED, EnumSet.of(PAY_REFUNDING));
        TRANSITIONS.put(PAY_REFUNDING, EnumSet.of(PAY_REFUNDED));
        TRANSITIONS.put(PAY_REFUNDED, EnumSet.noneOf(PaymentStatus.class));
    }

    private final int code;
    private final String desc;

    PaymentStatus(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    public boolean canTransitionTo(PaymentStatus target) {
        if (target == null) {
            return false;
        }
        return TRANSITIONS.getOrDefault(this, EnumSet.noneOf(PaymentStatus.class)).contains(target);
    }

    public void assertCanTransitionTo(PaymentStatus target) {
        if (!canTransitionTo(target)) {
            throw new BizException(
                    ErrorCode.PAYMENT_STATUS_ILLEGAL,
                    String.format("非法支付单状态流转: %s(%d) -> %s(%s)",
                            this.name(), this.code,
                            target == null ? "NULL" : target.name(),
                            target == null ? "null" : target.code));
        }
    }

    public boolean isTerminal() {
        return this == PAY_REFUNDED;
    }

    public static PaymentStatus fromCode(int code) {
        for (PaymentStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("Unknown PaymentStatus code: " + code);
    }
}
