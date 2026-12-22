package com.ticket.common.redis.lua;

import lombok.Getter;

/**
 * Return code mapping for lua/bucket_deduct.lua.
 */
@Getter
public enum BucketDeductResult {

    SUCCESS(1L, "预扣分桶库存成功"),
    INSUFFICIENT_STOCK(0L, "当前分桶余量不足"),
    NOT_WARMED_UP(-1L, "票档库存尚未预热");

    private final long code;
    private final String desc;

    BucketDeductResult(long code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    public static BucketDeductResult fromCode(Long code) {
        if (code == null) {
            throw new IllegalStateException("bucket_deduct.lua returned null");
        }
        for (BucketDeductResult result : values()) {
            if (result.code == code) {
                return result;
            }
        }
        throw new IllegalStateException("Unexpected bucket_deduct.lua return code: " + code);
    }
}
