package com.aegis.gateway.common.exception;

import lombok.Getter;

@Getter
public class GatewayException extends RuntimeException {

    private final int httpStatus;
    private final String errorCode;

    public GatewayException(int httpStatus, String errorCode, String message) {
        super(message);
        this.httpStatus = httpStatus;
        this.errorCode = errorCode;
    }
}
