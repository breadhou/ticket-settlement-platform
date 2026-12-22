package com.ticket.common.core.exception;

import lombok.Getter;

/**
 * Unified domain/business runtime exception.
 */
@Getter
public class BizException extends RuntimeException {

    private final ErrorCode errorCode;
    private final int code;

    public BizException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
        this.code = errorCode.getCode();
    }

    public BizException(ErrorCode errorCode, String detailMessage) {
        super(detailMessage);
        this.errorCode = errorCode;
        this.code = errorCode.getCode();
    }

    public BizException(ErrorCode errorCode, String detailMessage, Throwable cause) {
        super(detailMessage, cause);
        this.errorCode = errorCode;
        this.code = errorCode.getCode();
    }
}
