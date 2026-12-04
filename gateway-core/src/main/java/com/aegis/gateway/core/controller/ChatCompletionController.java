package com.aegis.gateway.core.controller;

import com.aegis.gateway.common.constant.GatewayConstants;
import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.ratelimit.DualRateLimiter;
import com.aegis.gateway.core.ratelimit.TokenEstimator;
import com.aegis.gateway.core.router.ResilientLlmOrchestrator;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

@Slf4j
@RestController
@RequestMapping("/v1")
@RequiredArgsConstructor
public class ChatCompletionController {

    private final GatewayProperties gatewayProperties;
    private final TokenEstimator tokenEstimator;
    private final DualRateLimiter dualRateLimiter;
    private final ResilientLlmOrchestrator orchestrator;

    @PostMapping(value = "/chat/completions", produces = {MediaType.APPLICATION_JSON_VALUE, MediaType.TEXT_EVENT_STREAM_VALUE})
    public Object chatCompletions(@Valid @RequestBody ChatCompletionRequest request, ServerWebExchange exchange) {
        String traceId = String.valueOf(exchange.getAttributes().get(GatewayConstants.TRACE_ID_ATTR));
        GatewayProperties.TenantConfig tenant = (GatewayProperties.TenantConfig)
                exchange.getAttributes().get(GatewayConstants.TENANT_ATTR);

        validateModelAccess(tenant, request.getModel());

        int estimatedTokens = tokenEstimator.estimateTotalPreDeductTokens(
                request, gatewayProperties.getRateLimit().getDefaultEstimatedCompletionTokens());

        if (request.isStreamEnabled()) {
            exchange.getResponse().getHeaders().setContentType(MediaType.TEXT_EVENT_STREAM);
            AtomicInteger actualTokens = new AtomicInteger(0);

            return dualRateLimiter.tryAcquire(tenant, estimatedTokens)
                    .flatMapMany(decision -> {
                        if (!decision.allowed()) {
                            return Flux.error(new GatewayException(429, decision.reason(),
                                    "Rate limit exceeded: " + decision.reason()
                                            + " (remainingRpm=" + decision.remainingRpm()
                                            + ", remainingTpm=" + decision.remainingTpm() + ")"));
                        }
                        return orchestrator.executeChatStream(traceId, request, actualTokens::set)
                                .doFinally(signal -> {
                                    int reported = actualTokens.get();
                                    if (reported > 0) {
                                        dualRateLimiter.reconcileTpm(tenant, estimatedTokens, reported).subscribe();
                                    }
                                });
                    });
        }

        AtomicInteger actualTokens = new AtomicInteger(0);
        return dualRateLimiter.tryAcquire(tenant, estimatedTokens)
                .flatMap(decision -> {
                    if (!decision.allowed()) {
                        return Mono.error(new GatewayException(429, decision.reason(),
                                "Rate limit exceeded: " + decision.reason()));
                    }
                    return orchestrator.executeChat(traceId, request, actualTokens::set)
                            .doFinally(signal -> {
                                int reported = actualTokens.get();
                                if (reported > 0) {
                                    dualRateLimiter.reconcileTpm(tenant, estimatedTokens, reported).subscribe();
                                }
                            });
                });
    }

    private void validateModelAccess(GatewayProperties.TenantConfig tenant, String logicalModel) {
        if (tenant == null) {
            return;
        }
        List<String> allowed = tenant.getAllowedModels();
        if (allowed != null && !allowed.isEmpty() && !allowed.contains("*") && !allowed.contains(logicalModel)) {
            throw new GatewayException(403, "MODEL_ACCESS_DENIED",
                    "Tenant [" + tenant.getName() + "] is not allowed to access model: " + logicalModel);
        }
    }
}
