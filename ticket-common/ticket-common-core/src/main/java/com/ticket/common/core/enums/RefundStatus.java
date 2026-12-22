package com.ticket.common.core.enums;

import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import lombok.Getter;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Refund order state machine (t_refund_order.status).
 */
@Getter
public enum RefundStatus {

    INIT(10, "退款待发起"),
    PROCESSING(20, "退款处理中"),
    SUCCESS(30, "退款成功"),
    FAILED(40, "退款失败");

    private static final Map<RefundStatus, Set<RefundStatus>> TRANSITIONS = new EnumMap<>(RefundStatus.class);

    static {
        TRANSITIONS.put(INIT, EnumSet.of(PROCESSING));
        TRANSITIONS.put(PROCESSING, EnumSet.of(SUCCESS, FAILED));
        TRANSITIONS.put(FAILED, EnumSet.of(PROCESSING));
        TRANSITIONS.put(SUCCESS, EnumSet.noneOf(RefundStatus.class));
    }

    private final int code;
    private final String desc;

    RefundStatus(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    public boolean canTransitionTo(RefundStatus target) {
        if (target == null) {
            return false;
        }
        return TRANSITIONS.getOrDefault(this, EnumSet.noneOf(RefundStatus.class)).contains(target);
    }

    public void assertCanTransitionTo(RefundStatus target) {
        if (!canTransitionTo(target)) {
            throw new BizException(
                    ErrorCode.PAYMENT_STATUS_ILLEGAL,
                    String.format("非法退款单状态流转: %s(%d) -> %s(%s)",
                            this.name(), this.code,
                            target == null ? "NULL" : target.name(),
                            target == null ? "null" : target.code));
        }
    }

    public boolean isTerminal() {
        return this == SUCCESS;
    }

    public static RefundStatus fromCode(int code) {
        for (RefundStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("Unknown RefundStatus code: " + code);
    }
}
