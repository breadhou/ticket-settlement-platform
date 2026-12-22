package com.ticket.common.redis.lua;

import lombok.Getter;

/**
 * Return code mapping for lua/limit_reserve.lua.
 */
@Getter
public enum LimitReserveResult {

    SUCCESS(1L, "预占限购额度成功"),
    DUPLICATE_REQUEST(-1L, "重复请求"),
    LIMIT_EXCEEDED(-2L, "超出单用户限购上限");

    private final long code;
    private final String desc;

    LimitReserveResult(long code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    public static LimitReserveResult fromCode(Long code) {
        if (code == null) {
            throw new IllegalStateException("limit_reserve.lua returned null");
        }
        for (LimitReserveResult result : values()) {
            if (result.code == code) {
                return result;
            }
        }
        throw new IllegalStateException("Unexpected limit_reserve.lua return code: " + code);
    }
}
