package com.aegis.gateway.core.router;

import com.aegis.gateway.common.constant.GatewayConstants;
import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatCompletionResponse;
import com.aegis.gateway.common.dto.EmbeddingRequest;
import com.aegis.gateway.common.dto.EmbeddingResponse;
import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.observability.event.LlmCallEvent;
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

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * 容灾编排器：
 * - 为每个上游通道绑定独立的 Resilience4j CircuitBreaker；
 * - 非流式：上游超时/429/5xx/熔断打开时自动 Failover 至下一个备用通道；
 * - 流式（SSE）：严格遵守「首字前 Failover，首字后不切换」边界，防止前端输出拼接错乱；
 * - 异步采集调用指标（TTFT、总耗时、Token、费用）并回调缓存回填钩子。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ResilientLlmOrchestrator {

    private final DynamicRouter dynamicRouter;
    private final ProviderRegistry providerRegistry;
    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final ObjectMapper objectMapper;
    private final AsyncCallEventPublisher eventPublisher;

    public Mono<ChatCompletionResponse> executeChat(String traceId,
                                                    ChatCompletionRequest request,
                                                    IntConsumer onActualTokens) {
        return executeChat(traceId, 0L, request, onActualTokens, null);
    }

    public Mono<ChatCompletionResponse> executeChat(String traceId,
                                                    Long tenantId,
                                                    ChatCompletionRequest request,
                                                    IntConsumer onActualTokens,
                                                    Consumer<String> onReplyCompleted) {
        List<ProviderChannelConfig> candidates = dynamicRouter.resolveCandidateChannels(request.getModel());
        return tryChatCandidate(traceId, tenantId, request, candidates, 0, onActualTokens, onReplyCompleted);
    }

    public Flux<ServerSentEvent<String>> executeChatStream(String traceId,
                                                           ChatCompletionRequest request,
                                                           IntConsumer onActualTokens) {
        return executeChatStream(traceId, 0L, request, onActualTokens, null);
    }

    public Flux<ServerSentEvent<String>> executeChatStream(String traceId,
                                                           Long tenantId,
                                                           ChatCompletionRequest request,
                                                           IntConsumer onActualTokens,
                                                           Consumer<String> onReplyCompleted) {
        List<ProviderChannelConfig> candidates = dynamicRouter.resolveCandidateChannels(request.getModel());
        return tryStreamCandidate(traceId, tenantId, request, candidates, 0, onActualTokens, onReplyCompleted);
    }

    public Mono<EmbeddingResponse> executeEmbeddings(String traceId,
                                                     Long tenantId,
                                                     EmbeddingRequest request,
                                                     IntConsumer onActualTokens) {
        List<ProviderChannelConfig> candidates = dynamicRouter.resolveCandidateChannels(request.getModel());
        return tryEmbeddingCandidate(traceId, tenantId, request, candidates, 0, onActualTokens);
    }

    private Mono<EmbeddingResponse> tryEmbeddingCandidate(String traceId,
                                                          Long tenantId,
                                                          EmbeddingRequest request,
                                                          List<ProviderChannelConfig> candidates,
                                                          int index,
                                                          IntConsumer onActualTokens) {
        ProviderChannelConfig channel = candidates.get(index);
        LlmProviderAdapter adapter = providerRegistry.getAdapter(channel.getProviderType());
        CircuitBreaker cb = circuitBreakerRegistry.circuitBreaker("channel-" + channel.getChannelName());
        long startNanos = System.nanoTime();

        return adapter.embeddings(channel, request)
                .transformDeferred(CircuitBreakerOperator.of(cb))
                .doOnSuccess(resp -> {
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    int promptTokens = resp != null && resp.getUsage() != null && resp.getUsage().getPromptTokens() != null
                            ? resp.getUsage().getPromptTokens() : 0;
                    int totalTokens = resp != null && resp.getUsage() != null && resp.getUsage().getTotalTokens() != null
                            ? resp.getUsage().getTotalTokens() : promptTokens;
                    if (totalTokens > 0) {
                        onActualTokens.accept(totalTokens);
                    }
                    BigDecimal cost = AsyncCallEventPublisher.calculateCost(channel, promptTokens, 0);
                    publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                            200, false, totalMs, totalMs, promptTokens, 0, cost, false, null, Instant.now()));
                    log.info("[traceId={}] Embeddings succeeded | model={} -> channel={} | total={}ms | tokens={}",
                            traceId, request.getModel(), channel.getChannelName(), totalMs, totalTokens);
                })
                .onErrorResume(ex -> {
                    if (index + 1 < candidates.size() && isRetryableForFailover(ex)) {
                        log.warn("[traceId={}] Embedding channel [{}] failed ({}), failing over to [{}]",
                                traceId, channel.getChannelName(), ex.getMessage(), candidates.get(index + 1).getChannelName());
                        return tryEmbeddingCandidate(traceId, tenantId, request, candidates, index + 1, onActualTokens);
                    }
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    Throwable finalErr = wrapFinalError(ex);
                    int status = finalErr instanceof GatewayException ge ? ge.getHttpStatus() : 502;
                    publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                            status, false, -1, totalMs, 0, 0, BigDecimal.ZERO, false, finalErr.getMessage(), Instant.now()));
                    return Mono.error(finalErr);
                });
    }

    private Mono<ChatCompletionResponse> tryChatCandidate(String traceId,
                                                          Long tenantId,
                                                          ChatCompletionRequest request,
                                                          List<ProviderChannelConfig> candidates,
                                                          int index,
                                                          IntConsumer onActualTokens,
                                                          Consumer<String> onReplyCompleted) {
        ProviderChannelConfig channel = candidates.get(index);
        LlmProviderAdapter adapter = providerRegistry.getAdapter(channel.getProviderType());
        CircuitBreaker cb = circuitBreakerRegistry.circuitBreaker("channel-" + channel.getChannelName());
        long startNanos = System.nanoTime();

        return adapter.chatCompletion(channel, request)
                .transformDeferred(CircuitBreakerOperator.of(cb))
                .doOnSuccess(resp -> {
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    int promptTokens = resp != null && resp.getUsage() != null && resp.getUsage().getPromptTokens() != null
                            ? resp.getUsage().getPromptTokens() : 0;
                    int completionTokens = resp != null && resp.getUsage() != null && resp.getUsage().getCompletionTokens() != null
                            ? resp.getUsage().getCompletionTokens() : 0;
                    int totalTokens = resp != null && resp.getUsage() != null && resp.getUsage().getTotalTokens() != null
                            ? resp.getUsage().getTotalTokens() : (promptTokens + completionTokens);

                    if (totalTokens > 0) {
                        onActualTokens.accept(totalTokens);
                    }
                    if (onReplyCompleted != null && resp != null && resp.getChoices() != null && !resp.getChoices().isEmpty()) {
                        var msg = resp.getChoices().get(0).getMessage();
                        if (msg != null && msg.getContent() != null) {
                            onReplyCompleted.accept(msg.getContent());
                        }
                    }

                    BigDecimal cost = AsyncCallEventPublisher.calculateCost(channel, promptTokens, completionTokens);
                    publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                            200, false, totalMs, totalMs, promptTokens, completionTokens, cost, false, null, Instant.now()));

                    log.info("[traceId={}] Chat succeeded | model={} -> channel={} | total={}ms | tokens={}",
                            traceId, request.getModel(), channel.getChannelName(), totalMs, totalTokens);
                })
                .onErrorResume(ex -> {
                    if (index + 1 < candidates.size() && isRetryableForFailover(ex)) {
                        log.warn("[traceId={}] Channel [{}] failed ({}), failing over to [{}]",
                                traceId, channel.getChannelName(), ex.getMessage(), candidates.get(index + 1).getChannelName());
                        return tryChatCandidate(traceId, tenantId, request, candidates, index + 1, onActualTokens, onReplyCompleted);
                    }
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    Throwable finalErr = wrapFinalError(ex);
                    int status = finalErr instanceof GatewayException ge ? ge.getHttpStatus() : 502;
                    publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                            status, false, -1, totalMs, 0, 0, BigDecimal.ZERO, false, finalErr.getMessage(), Instant.now()));
                    return Mono.error(finalErr);
                });
    }

    private Flux<ServerSentEvent<String>> tryStreamCandidate(String traceId,
                                                             Long tenantId,
                                                             ChatCompletionRequest request,
                                                             List<ProviderChannelConfig> candidates,
                                                             int index,
                                                             IntConsumer onActualTokens,
                                                             Consumer<String> onReplyCompleted) {
        ProviderChannelConfig channel = candidates.get(index);
        LlmProviderAdapter adapter = providerRegistry.getAdapter(channel.getProviderType());
        CircuitBreaker cb = circuitBreakerRegistry.circuitBreaker("channel-" + channel.getChannelName());
        long startNanos = System.nanoTime();

        AtomicBoolean firstTokenEmitted = new AtomicBoolean(false);
        AtomicLong firstTokenNanos = new AtomicLong(-1L);
        AtomicInteger promptTokens = new AtomicInteger(0);
        AtomicInteger completionTokens = new AtomicInteger(0);
        AtomicInteger totalTokens = new AtomicInteger(0);
        StringBuilder replyAccumulator = new StringBuilder();

        return adapter.chatCompletionStream(channel, request)
                .transformDeferred(CircuitBreakerOperator.of(cb))
                .doOnNext(event -> {
                    if (firstTokenEmitted.compareAndSet(false, true)) {
                        firstTokenNanos.set(System.nanoTime());
                    }
                    inspectStreamChunk(event.data(), promptTokens, completionTokens, totalTokens, replyAccumulator);
                })
                .doOnComplete(() -> {
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    long ttftMs = firstTokenNanos.get() > 0 ? (firstTokenNanos.get() - startNanos) / 1_000_000 : -1;
                    if (totalTokens.get() > 0) {
                        onActualTokens.accept(totalTokens.get());
                    }
                    if (onReplyCompleted != null && !replyAccumulator.isEmpty()) {
                        onReplyCompleted.accept(replyAccumulator.toString());
                    }

                    BigDecimal cost = AsyncCallEventPublisher.calculateCost(channel, promptTokens.get(), completionTokens.get());
                    publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                            200, true, ttftMs, totalMs, promptTokens.get(), completionTokens.get(), cost, false, null, Instant.now()));

                    log.info("[traceId={}] Stream succeeded | model={} -> channel={} | ttft={}ms | total={}ms | tokens={}",
                            traceId, request.getModel(), channel.getChannelName(), ttftMs, totalMs, totalTokens.get());
                })
                .doOnCancel(() -> log.warn("[traceId={}] Client disconnected early; upstream cancelled | channel={}",
                        traceId, channel.getChannelName()))
                .onErrorResume(ex -> {
                    if (!firstTokenEmitted.get() && index + 1 < candidates.size() && isRetryableForFailover(ex)) {
                        log.warn("[traceId={}] Pre-first-token failure on [{}] ({}), failing over to [{}]",
                                traceId, channel.getChannelName(), ex.getMessage(), candidates.get(index + 1).getChannelName());
                        return tryStreamCandidate(traceId, tenantId, request, candidates, index + 1, onActualTokens, onReplyCompleted);
                    }
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    long ttftMs = firstTokenNanos.get() > 0 ? (firstTokenNanos.get() - startNanos) / 1_000_000 : -1;
                    if (firstTokenEmitted.get()) {
                        log.error("[traceId={}] Mid-stream failure on [{}] after first token emitted; skipping failover to avoid corrupted output: {}",
                                traceId, channel.getChannelName(), ex.getMessage());
                        publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                                502, true, ttftMs, totalMs, promptTokens.get(), completionTokens.get(), BigDecimal.ZERO,
                                false, "MID_STREAM_ERROR: " + ex.getMessage(), Instant.now()));
                        return Flux.just(ServerSentEvent.<String>builder()
                                .event("error")
                                .data("{\"error\":{\"code\":\"MID_STREAM_ERROR\",\"message\":\"Upstream interrupted mid-stream\"}}")
                                .build());
                    }
                    Throwable finalErr = wrapFinalError(ex);
                    int status = finalErr instanceof GatewayException ge ? ge.getHttpStatus() : 502;
                    publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                            status, true, -1, totalMs, 0, 0, BigDecimal.ZERO, false, finalErr.getMessage(), Instant.now()));
                    return Flux.error(finalErr);
                });
    }

    private void publishEvent(LlmCallEvent event) {
        if (eventPublisher != null) {
            eventPublisher.publish(event);
        }
    }

    private boolean isRetryableForFailover(Throwable ex) {
        if (ex instanceof CallNotPermittedException || ex instanceof TimeoutException) {
            return true;
        }
        if (ex instanceof GatewayException ge) {
            int status = ge.getHttpStatus();
            return status == 429 || status >= 500 || status == 408;
        }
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

    private void inspectStreamChunk(String data,
                                    AtomicInteger promptTokens,
                                    AtomicInteger completionTokens,
                                    AtomicInteger totalTokens,
                                    StringBuilder replyAccumulator) {
        if (data == null || data.isBlank() || GatewayConstants.SSE_DONE.equals(data.trim())) {
            return;
        }
        try {
            JsonNode root = objectMapper.readTree(data);
            JsonNode choices = root.path("choices");
            if (choices.isArray() && !choices.isEmpty()) {
                JsonNode content = choices.get(0).path("delta").path("content");
                if (content.isTextual()) {
                    replyAccumulator.append(content.asText());
                }
            }
            JsonNode usage = root.path("usage");
            if (!usage.isMissingNode() && !usage.isNull()) {
                if (usage.path("prompt_tokens").isInt()) {
                    promptTokens.set(usage.path("prompt_tokens").asInt());
                }
                if (usage.path("completion_tokens").isInt()) {
                    completionTokens.set(usage.path("completion_tokens").asInt());
                }
                if (usage.path("total_tokens").isInt() && usage.path("total_tokens").asInt() > 0) {
                    totalTokens.set(usage.path("total_tokens").asInt());
                }
            }
        } catch (Exception ignored) {
        }
    }
}
