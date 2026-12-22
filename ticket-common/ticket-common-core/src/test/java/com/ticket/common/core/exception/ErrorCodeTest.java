package com.ticket.common.core.exception;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ErrorCodeTest {

    @Test
    void shouldLookupErrorCodeByNumericCode() {
        assertEquals(ErrorCode.SUCCESS, ErrorCode.fromCode(0));
        assertEquals(ErrorCode.HOLDER_INVALID, ErrorCode.fromCode(10005));
        assertEquals(ErrorCode.GRAB_TOKEN_INVALID, ErrorCode.fromCode(10006));
        assertEquals(ErrorCode.STOCK_SOLD_OUT, ErrorCode.fromCode(20005));
        assertEquals(ErrorCode.TOO_MANY_REQUESTS, ErrorCode.fromCode(42900));

        assertEquals(Optional.of(ErrorCode.HOLDER_INVALID), ErrorCode.findByCode(10005));
        assertEquals(Optional.empty(), ErrorCode.findByCode(99999));
        assertEquals(ErrorCode.INTERNAL_ERROR, ErrorCode.fromCode(99999));
    }
}
