package com.ticket.common.core.exception;

import lombok.Getter;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Platform unified business & system error codes.
 * Frozen in specs/02-api-and-feign-contracts.md.
 */
@Getter
public enum ErrorCode {

    SUCCESS(0, "OK", 200),

    // 4xxxx: Client / Auth / Rate-Limit
    BAD_REQUEST(40000, "请求参数非法或缺失", 400),
    UNAUTHORIZED(40100, "未登录或令牌无效/已过期", 401),
    FORBIDDEN(40300, "无权限访问或账户已风控封禁", 403),
    NOT_FOUND(40400, "请求的资源不存在", 404),
    CONFLICT(40900, "状态冲突或并发修改失败", 409),
    TOO_MANY_REQUESTS(42900, "当前排队人数过多，请稍后重试", 429),

    // 5xxxx: System / Dependency
    INTERNAL_ERROR(50000, "系统内部异常", 500),
    SERVICE_UNAVAILABLE(50300, "下游服务暂不可用，请稍后重试", 503),

    // 10xxx: User & Holder
    USER_NOT_FOUND(10001, "用户不存在", 404),
    INVALID_CREDENTIALS(10002, "手机号或密码错误", 401),
    USER_ALREADY_EXISTS(10003, "手机号已注册", 409),
    HOLDER_DUPLICATE(10004, "该实名观演人已绑定", 409),
    HOLDER_INVALID(10005, "实名观演人不存在或不属于当前用户", 400),
    GRAB_TOKEN_INVALID(10006, "抢票防刷令牌无效、已使用或已过期", 400),

    // 20xxx: Event & Inventory
    EVENT_NOT_FOUND(20001, "演出场次不存在", 404),
    EVENT_NOT_ON_SALE(20002, "演出未开售或已停售", 400),
    TIER_NOT_FOUND(20003, "票档不存在", 404),
    STOCK_NOT_WARMED_UP(20004, "票档库存尚未完成预热", 409),
    STOCK_SOLD_OUT(20005, "很遗憾，票已售罄", 200),

    // 30xxx: Order & Grab
    DUPLICATE_GRAB_REQUEST(30001, "请勿重复提交抢票请求", 400),
    LIMIT_EXCEEDED(30002, "超出单用户单场限购张数", 400),
    ORDER_NOT_FOUND(30003, "订单不存在", 404),
    ORDER_STATUS_ILLEGAL(30004, "订单当前状态不允许此操作", 409),
    HOLDER_COUNT_MISMATCH(30005, "实名观演人数量与购票张数不一致", 400),

    // 40xxx: Payment, Refund & Reconcile
    PAYMENT_NOT_FOUND(40001, "支付单不存在", 404),
    PAYMENT_SIGN_INVALID(40002, "支付回调签名验证失败", 400),
    PAYMENT_AMOUNT_MISMATCH(40003, "支付回调金额与支付单不一致", 400),
    PAYMENT_STATUS_ILLEGAL(40004, "支付单当前状态不允许此操作", 409),
    REFUND_FAILED(40005, "退款调用失败", 500);

    private static final Map<Integer, ErrorCode> CODE_INDEX = new HashMap<>();

    static {
        for (ErrorCode errorCode : values()) {
            CODE_INDEX.put(errorCode.code, errorCode);
        }
    }

    private final int code;
    private final String message;
    private final int httpStatus;

    ErrorCode(int code, String message, int httpStatus) {
        this.code = code;
        this.message = message;
        this.httpStatus = httpStatus;
    }

    public static Optional<ErrorCode> findByCode(int code) {
        return Optional.ofNullable(CODE_INDEX.get(code));
    }

    public static ErrorCode fromCode(int code) {
        return CODE_INDEX.getOrDefault(code, INTERNAL_ERROR);
    }
}
