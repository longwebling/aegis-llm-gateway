package com.aegis.gateway.core.router;

import com.aegis.gateway.common.constant.GatewayConstants;
import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatCompletionResponse;
import com.aegis.gateway.common.dto.EmbeddingRequest;
import com.aegis.gateway.common.dto.EmbeddingResponse;
import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.core.ratelimit.TokenEstimator;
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
import reactor.core.publisher.SignalType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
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
    private final TokenEstimator tokenEstimator;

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
        return Flux.defer(() -> tryStreamCandidate(traceId, tenantId, request, candidates, 0, onActualTokens, onReplyCompleted));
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

        StreamState state = new StreamState();
        return adapter.chatCompletionStream(channel, request)
                .concatMapIterable(state::accept)
                .concatWith(Flux.defer(() -> state.terminated
                        ? Flux.empty()
                        : Flux.error(new GatewayException(502, "INCOMPLETE_STREAM",
                                "Upstream ended without finish_reason or [DONE]"))))
                .transformDeferred(CircuitBreakerOperator.of(cb))
                .doOnComplete(() -> {
                    if (!state.settled.compareAndSet(false, true)) return;
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    long ttftMs = state.firstTokenNanos > 0 ? (state.firstTokenNanos - startNanos) / 1_000_000 : -1;
                    if (state.totalTokens > 0) {
                        onActualTokens.accept(state.totalTokens);
                    }
                    if (onReplyCompleted != null && !state.reply.isEmpty()) {
                        onReplyCompleted.accept(state.reply.toString());
                    }

                    BigDecimal cost = AsyncCallEventPublisher.calculateCost(channel, state.promptTokens, state.completionTokens);
                    publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                            200, true, ttftMs, totalMs, state.promptTokens, state.completionTokens, cost, false, null, Instant.now()));

                    log.info("[traceId={}] Stream succeeded | model={} -> channel={} | ttft={}ms | total={}ms | tokens={}",
                            traceId, request.getModel(), channel.getChannelName(), ttftMs, totalMs, state.totalTokens);
                })
                .doFinally(signal -> {
                    // 先向上游传播取消，再结算。取消线程可能与最后一个 onNext 并发。
                    if (signal != SignalType.CANCEL || !state.settled.compareAndSet(false, true)) return;
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    var usage = state.cancelledUsage(request);
                    onActualTokens.accept(usage.prompt() + usage.completion());
                    long ttftMs = state.firstTokenNanos > 0 ? (state.firstTokenNanos - startNanos) / 1_000_000 : -1;
                    publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                            499, true, ttftMs, totalMs, usage.prompt(), usage.completion(),
                            AsyncCallEventPublisher.calculateCost(channel, usage.prompt(), usage.completion()),
                            false, "Client cancelled; usage=" + usage.source(), Instant.now(),
                            LlmCallEvent.Stage.UPSTREAM, "CLIENT_CANCELLED"));
                })
                .onErrorResume(ex -> {
                    if (!state.settled.compareAndSet(false, true)) return Flux.error(ex);
                    if (!state.committed && index + 1 < candidates.size() && isRetryableForFailover(ex)) {
                        log.warn("[traceId={}] Pre-first-token failure on [{}] ({}), failing over to [{}]",
                                traceId, channel.getChannelName(), ex.getMessage(), candidates.get(index + 1).getChannelName());
                        return tryStreamCandidate(traceId, tenantId, request, candidates, index + 1, onActualTokens, onReplyCompleted);
                    }
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    long ttftMs = state.firstTokenNanos > 0 ? (state.firstTokenNanos - startNanos) / 1_000_000 : -1;
                    if (state.committed) {
                        log.error("[traceId={}] Mid-stream failure on [{}] after first token emitted; skipping failover to avoid corrupted output: {}",
                                traceId, channel.getChannelName(), ex.getMessage());
                        publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                                502, true, ttftMs, totalMs, state.promptTokens, state.completionTokens, BigDecimal.ZERO,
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

    private record CancelledUsage(int prompt, int completion, String source) {}

    // 每次通道尝试独立维护状态，只有最终通道结算。
    private final class StreamState {
        private final AtomicBoolean settled = new AtomicBoolean();
        private ServerSentEvent<String> pendingRole;
        private boolean committed;
        private boolean terminated;
        private long firstTokenNanos = -1;
        private int promptTokens;
        private int completionTokens;
        private int totalTokens;
        private final StringBuilder reply = new StringBuilder();
        private int extraTokens;
        private boolean hasPrompt;
        private boolean hasCompletion;

        private synchronized CancelledUsage cancelledUsage(ChatCompletionRequest request) {
            if (totalTokens > 0) {
                int prompt;
                if (hasPrompt) prompt = promptTokens;
                else if (hasCompletion) prompt = totalTokens - completionTokens;
                else prompt = tokenEstimator.estimatePromptTokens(request);
                prompt = Math.clamp(prompt, 0, totalTokens);
                return new CancelledUsage(prompt, totalTokens - prompt,
                        hasPrompt || hasCompletion ? "reported" : "reported-total, estimated-split");
            }
            int prompt = hasPrompt ? promptTokens : tokenEstimator.estimatePromptTokens(request);
            int completion = hasCompletion ? completionTokens : tokenEstimator.estimateTextTokens(reply.toString()) + extraTokens;
            return new CancelledUsage(prompt, completion, hasPrompt && hasCompletion ? "reported" : "estimated");
        }

        private synchronized List<ServerSentEvent<String>> accept(ServerSentEvent<String> event) {
            if (settled.get()) return List.of();
            String data = event.data();
            if ("error".equals(event.event())) {
                throw new GatewayException(502, "UPSTREAM_STREAM_ERROR", "Upstream sent an error event");
            }
            if (data == null || data.isBlank()) {
                return List.of(event);
            }
            if (GatewayConstants.SSE_DONE.equals(data.trim())) {
                terminated = true;
            } else {
                JsonNode root;
                try {
                    root = objectMapper.readTree(data);
                } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
                    throw new GatewayException(502, "INVALID_STREAM_CHUNK", "Invalid upstream SSE JSON");
                }
                if (root.hasNonNull("error")) {
                    throw new GatewayException(502, "UPSTREAM_STREAM_ERROR", "Upstream sent an error payload");
                }
                JsonNode usage = root.path("usage");
                hasPrompt |= usage.path("prompt_tokens").isIntegralNumber();
                hasCompletion |= usage.path("completion_tokens").isIntegralNumber();
                promptTokens = usage.path("prompt_tokens").asInt(promptTokens);
                completionTokens = usage.path("completion_tokens").asInt(completionTokens);
                totalTokens = usage.path("total_tokens").asInt(totalTokens);

                JsonNode choice = root.path("choices").path(0);
                JsonNode delta = choice.path("delta");
                String content = delta.path("content").asText("");
                reply.append(content);
                // 非正文增量不能拼入回答，按片估算，避免额外存储推理文本。
                for (String key : List.of("reasoning_content", "reasoning", "refusal", "tool_calls", "function_call")) {
                    JsonNode value = delta.get(key);
                    if (value != null && !value.isNull()) {
                        extraTokens += tokenEstimator.estimateTextTokens(value.isTextual() ? value.asText() : value.toString());
                    }
                }
                boolean generated = !content.isEmpty()
                        || !delta.path("reasoning_content").asText("").isEmpty()
                        || !delta.path("reasoning").asText("").isEmpty()
                        || !delta.path("tool_calls").isEmpty()
                        || delta.hasNonNull("function_call")
                        || !delta.path("refusal").asText("").isEmpty();
                if (generated && firstTokenNanos < 0) {
                    firstTokenNanos = System.nanoTime();
                }
                terminated |= !choice.path("finish_reason").asText("").isBlank();
                if (!committed && !generated && !terminated) {
                    // 仅保留角色帧，避免重试后混入主通道 ID 或无限积累空增量。
                    if (delta.hasNonNull("role")) {
                        pendingRole = event;
                    }
                    return List.of();
                }
            }
            committed = true;
            if (pendingRole != null) {
                var role = pendingRole;
                pendingRole = null;
                return List.of(role, event);
            }
            return List.of(event);
        }
    }
}
