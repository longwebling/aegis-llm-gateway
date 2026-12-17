package com.aegis.gateway.core.controller;

import com.aegis.gateway.common.constant.GatewayConstants;
import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.EmbeddingRequest;
import com.aegis.gateway.common.dto.EmbeddingResponse;
import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.core.cache.SemanticCacheService;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.guardrail.GuardrailService;
import com.aegis.gateway.core.guardrail.StreamingPiiRedactor;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.core.ratelimit.DualRateLimiter;
import com.aegis.gateway.core.ratelimit.TokenEstimator;
import com.aegis.gateway.core.router.ResilientLlmOrchestrator;
import com.aegis.gateway.observability.event.LlmCallEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

@Slf4j
@RestController
@RequestMapping("/v1")
@RequiredArgsConstructor
public class ChatCompletionController {

    private final GatewayProperties gatewayProperties;
    private final GuardrailService guardrailService;
    private final SemanticCacheService semanticCacheService;
    private final TokenEstimator tokenEstimator;
    private final DualRateLimiter dualRateLimiter;
    private final ResilientLlmOrchestrator orchestrator;
    private final AsyncCallEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    @PostMapping(value = "/chat/completions", produces = {MediaType.APPLICATION_JSON_VALUE, MediaType.TEXT_EVENT_STREAM_VALUE})
    public Object chatCompletions(@Valid @RequestBody ChatCompletionRequest request, ServerWebExchange exchange) {
        String traceId = String.valueOf(exchange.getAttributes().get(GatewayConstants.TRACE_ID_ATTR));
        GatewayProperties.TenantConfig tenant = (GatewayProperties.TenantConfig)
                exchange.getAttributes().get(GatewayConstants.TENANT_ATTR);
        Long tenantId = tenant != null ? tenant.getTenantId() : 0L;
        // 供 GlobalExceptionHandler 补发本地拦截事件时获取模型与模式
        exchange.getAttributes().put(GatewayConstants.MODEL_ATTR, request.getModel());
        exchange.getAttributes().put(GatewayConstants.STREAM_ATTR, request.isStreamEnabled());

        // 1. 租户模型 ACL 校验
        validateModelAccess(tenant, request.getModel());

        // 2. 输入安全护栏（Prompt 注入拦截 + PII 脱敏）
        GatewayProperties.GuardrailConfig guardrailCfg = gatewayProperties.getGuardrail();
        if (guardrailCfg.isEnabled()) {
            guardrailService.inspectAndSanitizeInput(
                    request, guardrailCfg.isBlockPromptInjection(), guardrailCfg.isRedactInputPii());
        }

        // 3. 语义缓存检索（满足防误命中规则才查缓存）
        GatewayProperties.RouteRuleConfig routeRule = gatewayProperties.getRoutes().get(request.getModel());
        boolean routeEnableCache = routeRule != null && routeRule.isEnableCache();
        boolean noCacheHeader = "true".equalsIgnoreCase(
                exchange.getRequest().getHeaders().getFirst(GatewayConstants.NO_CACHE_HEADER));
        boolean cacheEligible = semanticCacheService.isEligible(request, routeEnableCache, noCacheHeader);

        if (cacheEligible) {
            long cacheStartNanos = System.nanoTime();
            Optional<SemanticCacheService.CacheHit> hit = semanticCacheService.lookup(request);
            if (hit.isPresent()) {
                exchange.getResponse().getHeaders().set(GatewayConstants.CACHE_STATUS_HEADER, "HIT");
                long ttftMs = (System.nanoTime() - cacheStartNanos) / 1_000_000;
                eventPublisher.publish(new LlmCallEvent(
                        traceId, tenantId, request.getModel(), "semantic-cache",
                        200, request.isStreamEnabled(), ttftMs, ttftMs,
                        0, 0, BigDecimal.ZERO, true, null, Instant.now()
                ));
                if (request.isStreamEnabled()) {
                    exchange.getResponse().getHeaders().setContentType(MediaType.TEXT_EVENT_STREAM);
                    return semanticCacheService.replayAsStream(request.getModel(), hit.get().replyContent());
                }
                return Mono.just(semanticCacheService.buildNonStreamResponse(request.getModel(), hit.get().replyContent()));
            }
        }
        exchange.getResponse().getHeaders().set(GatewayConstants.CACHE_STATUS_HEADER, "MISS");

        // 4. RPM + TPM 双维度限流（预扣 + 结束异步校准）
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

                        Flux<ServerSentEvent<String>> stream = orchestrator.executeChatStream(
                                traceId, tenantId, request, actualTokens::set,
                                reply -> {
                                    if (cacheEligible) {
                                        String safeReply = guardrailCfg.isEnabled() && guardrailCfg.isRedactOutputPii()
                                                ? guardrailService.redactPii(reply) : reply;
                                        semanticCacheService.put(request, safeReply);
                                    }
                                });

                        // 5. 流式输出滑动窗口 PII 脱敏（含右边界封口判定与最大滞留保护）
                        if (guardrailCfg.isEnabled() && guardrailCfg.isRedactOutputPii()) {
                            StreamingPiiRedactor redactor = new StreamingPiiRedactor(
                                    guardrailService,
                                    objectMapper,
                                    guardrailCfg.getStreamWindowSize(),
                                    guardrailCfg.getStreamMaxHoldSize());
                            stream = redactor.apply(stream);
                        }

                        return stream.doFinally(signal -> {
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
                    return orchestrator.executeChat(traceId, tenantId, request, actualTokens::set,
                                    reply -> {
                                        if (cacheEligible) {
                                            String safeReply = guardrailCfg.isEnabled() && guardrailCfg.isRedactOutputPii()
                                                    ? guardrailService.redactPii(reply) : reply;
                                            semanticCacheService.put(request, safeReply);
                                        }
                                    })
                            .map(resp -> {
                                if (guardrailCfg.isEnabled() && guardrailCfg.isRedactOutputPii()
                                        && resp.getChoices() != null) {
                                    resp.getChoices().forEach(c -> {
                                        if (c.getMessage() != null && c.getMessage().getContent() != null) {
                                            c.getMessage().setContent(guardrailService.redactPii(c.getMessage().getContent()));
                                        }
                                    });
                                }
                                return resp;
                            })
                            .doFinally(signal -> {
                                int reported = actualTokens.get();
                                if (reported > 0) {
                                    dualRateLimiter.reconcileTpm(tenant, estimatedTokens, reported).subscribe();
                                }
                            });
                });
    }

    @PostMapping(value = "/embeddings", produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<EmbeddingResponse> embeddings(@Valid @RequestBody EmbeddingRequest request, ServerWebExchange exchange) {
        String traceId = String.valueOf(exchange.getAttributes().get(GatewayConstants.TRACE_ID_ATTR));
        GatewayProperties.TenantConfig tenant = (GatewayProperties.TenantConfig)
                exchange.getAttributes().get(GatewayConstants.TENANT_ATTR);
        Long tenantId = tenant != null ? tenant.getTenantId() : 0L;
        exchange.getAttributes().put(GatewayConstants.MODEL_ATTR, request.getModel());
        exchange.getAttributes().put(GatewayConstants.STREAM_ATTR, false);

        validateModelAccess(tenant, request.getModel());

        int estimatedTokens = tokenEstimator.estimateEmbeddingTokens(request);
        AtomicInteger actualTokens = new AtomicInteger(0);

        return dualRateLimiter.tryAcquire(tenant, estimatedTokens)
                .flatMap(decision -> {
                    if (!decision.allowed()) {
                        return Mono.error(new GatewayException(429, decision.reason(),
                                "Rate limit exceeded: " + decision.reason()));
                    }
                    return orchestrator.executeEmbeddings(traceId, tenantId, request, actualTokens::set)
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
