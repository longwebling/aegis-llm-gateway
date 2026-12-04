package com.aegis.gateway.core.exception;

import com.aegis.gateway.common.exception.GatewayException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import reactor.core.publisher.Mono;

import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(GatewayException.class)
    public Mono<ResponseEntity<Map<String, Object>>> handleGatewayException(GatewayException ex) {
        Map<String, Object> body = Map.of(
                "error", Map.of(
                        "code", ex.getErrorCode(),
                        "message", ex.getMessage()
                )
        );
        return Mono.just(ResponseEntity.status(ex.getHttpStatus()).body(body));
    }
}
