package com.aegis.gateway.core.router;

import com.aegis.gateway.common.constant.GatewayConstants;
import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatCompletionResponse;
import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.provider.adapter.LlmProviderAdapter;
import com.aegis.gateway.provider.adapter.ProviderRegistry;
import com.aegis.gateway.provider.model.ProviderChannelConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;

/**
 * 容灾编排器：
 * - 为每个上游通道绑定独立的 Resilience4j CircuitBreaker；
 * - 非流式：上游超时/429/5xx/熔断打开时自动 Failover 至下一个备用通道；
 * - 流式（SSE）：严格遵守「首字前 Failover，首字后不切换」边界，防止前端输出拼接错乱。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ResilientLlmOrchestrator {

    private final DynamicRouter dynamicRouter;
    private final ProviderRegistry providerRegistry;
    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final ObjectMapper objectMapper;

    public Mono<ChatCompletionResponse> executeChat(String traceId,
                                                    ChatCompletionRequest request,
                                                    IntConsumer onActualTokens) {
        List<ProviderChannelConfig> candidates = dynamicRouter.resolveCandidateChannels(request.getModel());
        return tryChatCandidate(traceId, request, candidates, 0, onActualTokens);
    }

    public Flux<ServerSentEvent<String>> executeChatStream(String traceId,
                                                           ChatCompletionRequest request,
                                                           IntConsumer onActualTokens) {
        List<ProviderChannelConfig> candidates = dynamicRouter.resolveCandidateChannels(request.getModel());
        return tryStreamCandidate(traceId, request, candidates, 0, onActualTokens);
    }

    private Mono<ChatCompletionResponse> tryChatCandidate(String traceId,
                                                          ChatCompletionRequest request,
                                                          List<ProviderChannelConfig> candidates,
                                                          int index,
                                                          IntConsumer onActualTokens) {
        ProviderChannelConfig channel = candidates.get(index);
        LlmProviderAdapter adapter = providerRegistry.getAdapter(channel.getProviderType());
        CircuitBreaker cb = circuitBreakerRegistry.circuitBreaker("channel-" + channel.getChannelName());
        long startNanos = System.nanoTime();

        return adapter.chatCompletion(channel, request)
                .transformDeferred(CircuitBreakerOperator.of(cb))
                .doOnSuccess(resp -> {
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    int actualTokens = resp != null && resp.getUsage() != null && resp.getUsage().getTotalTokens() != null
                            ? resp.getUsage().getTotalTokens()
                            : 0;
                    if (actualTokens > 0) {
                        onActualTokens.accept(actualTokens);
                    }
                    log.info("[traceId={}] Chat succeeded | model={} -> channel={} | total={}ms | tokens={}",
                            traceId, request.getModel(), channel.getChannelName(), totalMs, actualTokens);
                })
                .onErrorResume(ex -> {
                    if (index + 1 < candidates.size() && isRetryableForFailover(ex)) {
                        log.warn("[traceId={}] Channel [{}] failed ({}), failing over to [{}]",
                                traceId, channel.getChannelName(), ex.getMessage(), candidates.get(index + 1).getChannelName());
                        return tryChatCandidate(traceId, request, candidates, index + 1, onActualTokens);
                    }
                    return Mono.error(wrapFinalError(ex));
                });
    }

    private Flux<ServerSentEvent<String>> tryStreamCandidate(String traceId,
                                                             ChatCompletionRequest request,
                                                             List<ProviderChannelConfig> candidates,
                                                             int index,
                                                             IntConsumer onActualTokens) {
        ProviderChannelConfig channel = candidates.get(index);
        LlmProviderAdapter adapter = providerRegistry.getAdapter(channel.getProviderType());
        CircuitBreaker cb = circuitBreakerRegistry.circuitBreaker("channel-" + channel.getChannelName());
        long startNanos = System.nanoTime();

        AtomicBoolean firstTokenEmitted = new AtomicBoolean(false);
        AtomicLong firstTokenNanos = new AtomicLong(-1L);
        AtomicInteger actualTokens = new AtomicInteger(0);

        return adapter.chatCompletionStream(channel, request)
                .transformDeferred(CircuitBreakerOperator.of(cb))
                .doOnNext(event -> {
                    if (firstTokenEmitted.compareAndSet(false, true)) {
                        firstTokenNanos.set(System.nanoTime());
                    }
                    extractUsageTokensIfPresent(event.data(), actualTokens);
                })
                .doOnComplete(() -> {
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    long ttftMs = firstTokenNanos.get() > 0 ? (firstTokenNanos.get() - startNanos) / 1_000_000 : -1;
                    if (actualTokens.get() > 0) {
                        onActualTokens.accept(actualTokens.get());
                    }
                    log.info("[traceId={}] Stream succeeded | model={} -> channel={} | ttft={}ms | total={}ms | tokens={}",
                            traceId, request.getModel(), channel.getChannelName(), ttftMs, totalMs, actualTokens.get());
                })
                .doOnCancel(() -> log.warn("[traceId={}] Client disconnected early; upstream cancelled | channel={}",
                        traceId, channel.getChannelName()))
                .onErrorResume(ex -> {
                    if (!firstTokenEmitted.get() && index + 1 < candidates.size() && isRetryableForFailover(ex)) {
                        log.warn("[traceId={}] Pre-first-token failure on [{}] ({}), failing over to [{}]",
                                traceId, channel.getChannelName(), ex.getMessage(), candidates.get(index + 1).getChannelName());
                        return tryStreamCandidate(traceId, request, candidates, index + 1, onActualTokens);
                    }
                    if (firstTokenEmitted.get()) {
                        log.error("[traceId={}] Mid-stream failure on [{}] after first token emitted; skipping failover to avoid corrupted output: {}",
                                traceId, channel.getChannelName(), ex.getMessage());
                        return Flux.just(ServerSentEvent.<String>builder()
                                .event("error")
                                .data("{\"error\":{\"code\":\"MID_STREAM_ERROR\",\"message\":\"Upstream interrupted mid-stream\"}}")
                                .build());
                    }
                    return Flux.error(wrapFinalError(ex));
                });
    }

    private boolean isRetryableForFailover(Throwable ex) {
        if (ex instanceof CallNotPermittedException || ex instanceof TimeoutException) {
            return true;
        }
        if (ex instanceof GatewayException ge) {
            int status = ge.getHttpStatus();
            return status == 429 || status >= 500 || status == 408;
        }
        // Network/connection errors are retryable before first token
        return true;
    }

    private Throwable wrapFinalError(Throwable ex) {
        if (ex instanceof GatewayException) {
            return ex;
        }
        if (ex instanceof CallNotPermittedException) {
            return new GatewayException(503, "CIRCUIT_BREAKER_OPEN", "Upstream circuit breaker is open");
        }
        if (ex instanceof TimeoutException) {
            return new GatewayException(504, "UPSTREAM_TIMEOUT", "All upstream channels timed out");
        }
        return new GatewayException(502, "UPSTREAM_UNAVAILABLE", "All upstream channels failed: " + ex.getMessage());
    }

    private void extractUsageTokensIfPresent(String data, AtomicInteger holder) {
        if (data == null || data.isBlank() || GatewayConstants.SSE_DONE.equals(data.trim())) {
            return;
        }
        if (!data.contains("\"usage\"")) {
            return;
        }
        try {
            JsonNode root = objectMapper.readTree(data);
            JsonNode total = root.path("usage").path("total_tokens");
            if (total.isInt() && total.asInt() > 0) {
                holder.set(total.asInt());
            }
        } catch (Exception ignored) {
        }
    }
}
