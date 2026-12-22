package com.ticket.common.mq.constants;

/**
 * Frozen RocketMQ Topic and Consumer Group constants.
 * Frozen in specs/03-redis-lua-and-mq-contracts.md.
 */
public final class MqTopicConstants {

    private MqTopicConstants() {
    }

    // ==================== Topics ====================

    public static final String TOPIC_CACHE_INVALIDATE = "TOPIC_CACHE_INVALIDATE";
    public static final String TOPIC_ORDER_CREATE = "TOPIC_ORDER_CREATE";
    public static final String TOPIC_STOCK_DEDUCT_DB = "TOPIC_STOCK_DEDUCT_DB";
    public static final String TOPIC_ORDER_DELAY_CLOSE = "TOPIC_ORDER_DELAY_CLOSE";
    public static final String TOPIC_ORDER_CLOSED = "TOPIC_ORDER_CLOSED";
    public static final String TOPIC_PAYMENT_SUCCESS = "TOPIC_PAYMENT_SUCCESS";
    public static final String TOPIC_ORDER_ISSUED = "TOPIC_ORDER_ISSUED";
    public static final String TOPIC_AUTO_REFUND = "TOPIC_AUTO_REFUND";
    public static final String TOPIC_REFUND_SUCCESS = "TOPIC_REFUND_SUCCESS";

    // ==================== Consumer Groups ====================

    public static final String CG_INVENTORY_CACHE_INVALIDATE = "cg-inventory-cache-invalidate";
    public static final String CG_ORDER_CREATE = "cg-order-create";
    public static final String CG_INVENTORY_STOCK_DEDUCT = "cg-inventory-stock-deduct";
    public static final String CG_ORDER_DELAY_CLOSE = "cg-order-delay-close";
    public static final String CG_INVENTORY_ORDER_CLOSED = "cg-inventory-order-closed";
    public static final String CG_PAYMENT_ORDER_CLOSED = "cg-payment-order-closed";
    public static final String CG_ORDER_PAYMENT_SUCCESS = "cg-order-payment-success";
    public static final String CG_INVENTORY_ORDER_ISSUED = "cg-inventory-order-issued";
    public static final String CG_USER_ORDER_ISSUED = "cg-user-order-issued";
    public static final String CG_PAYMENT_AUTO_REFUND = "cg-payment-auto-refund";
    public static final String CG_ORDER_REFUND_SUCCESS = "cg-order-refund-success";
    public static final String CG_USER_REFUND_SUCCESS = "cg-user-refund-success";

    // ==================== Producer Groups ====================

    public static final String PG_ORDER_TX = "pg-order-create-tx";
}
