package com.aegis.gateway.core.exception;

import com.aegis.gateway.common.constant.GatewayConstants;
import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.observability.event.LlmCallEvent;
import com.aegis.gateway.observability.event.LlmCallEvent.Stage;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.Map;
import java.util.Optional;

@RestControllerAdvice
@RequiredArgsConstructor
public class GlobalExceptionHandler {

    /**
     * 网关本地拦截类错误码 → 链路阶段。
     * 上游类错误（CIRCUIT_BREAKER_OPEN / UPSTREAM_*）已由 ResilientLlmOrchestrator 发布事件，此处不重复发布。
     */
    private static final Map<String, Stage> LOCAL_BLOCK_STAGES = Map.of(
            "MODEL_ACCESS_DENIED", Stage.ACL,
            "PROMPT_INJECTION_DETECTED", Stage.GUARDRAIL,
            "RPM_LIMIT_EXCEEDED", Stage.RATE_LIMIT,
            "TPM_LIMIT_EXCEEDED", Stage.RATE_LIMIT,
            "MODEL_ROUTE_NOT_FOUND", Stage.ROUTER,
            "NO_AVAILABLE_CHANNEL", Stage.ROUTER
    );

    private final AsyncCallEventPublisher eventPublisher;

    @ExceptionHandler(GatewayException.class)
    public Mono<ResponseEntity<Map<String, Object>>> handleGatewayException(GatewayException ex, ServerWebExchange exchange) {
        stageOf(ex.getErrorCode()).ifPresent(stage -> publishBlockedEvent(ex, exchange, stage));
        Map<String, Object> body = Map.of(
                "error", Map.of(
                        "code", ex.getErrorCode(),
                        "message", ex.getMessage()
                )
        );
        return Mono.just(ResponseEntity.status(ex.getHttpStatus()).body(body));
    }

    static Optional<Stage> stageOf(String errorCode) {
        return Optional.ofNullable(errorCode).map(LOCAL_BLOCK_STAGES::get);
    }

    private void publishBlockedEvent(GatewayException ex, ServerWebExchange exchange, Stage stage) {
        Map<String, Object> attrs = exchange.getAttributes();
        Object tenant = attrs.get(GatewayConstants.TENANT_ATTR);
        Long tenantId = tenant instanceof GatewayProperties.TenantConfig t ? t.getTenantId() : null;
        Object model = attrs.get(GatewayConstants.MODEL_ATTR);
        boolean stream = Boolean.TRUE.equals(attrs.get(GatewayConstants.STREAM_ATTR));
        Object start = attrs.get(GatewayConstants.START_NANOS_ATTR);
        long latencyMs = start instanceof Long s ? (System.nanoTime() - s) / 1_000_000 : 0L;

        eventPublisher.publish(LlmCallEvent.blocked(
                String.valueOf(attrs.get(GatewayConstants.TRACE_ID_ATTR)), tenantId,
                model != null ? model.toString() : "-", ex.getHttpStatus(), stream, latencyMs,
                stage, ex.getErrorCode(), ex.getMessage()));
    }
}
