package com.aegis.gateway.core.router;

import com.aegis.gateway.common.constant.GatewayConstants;
import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatCompletionResponse;
import com.aegis.gateway.common.dto.EmbeddingRequest;
import com.aegis.gateway.common.dto.EmbeddingResponse;
import com.aegis.gateway.common.dto.Usage;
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
import java.time.Duration;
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

    public List<ProviderChannelConfig> resolveCandidates(String model) {
        return dynamicRouter.resolveCandidateChannels(model);
    }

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
        return tryChatCandidate(traceId, tenantId, request, resolveCandidates(request.getModel()), 0,
                onActualTokens, new ReplyCallback(onReplyCompleted, false));
    }

    /** 复用限流前选好的通道，仅将可安全回放的普通文本传给缓存。 */
    public Mono<ChatCompletionResponse> executeChat(String traceId,
                                                    Long tenantId,
                                                    ChatCompletionRequest request,
                                                    IntConsumer onActualTokens,
                                                    Consumer<String> onCacheableReply,
                                                    List<ProviderChannelConfig> candidates) {
        return tryChatCandidate(traceId, tenantId, request, candidates, 0,
                onActualTokens, new ReplyCallback(onCacheableReply, true));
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
        List<ProviderChannelConfig> candidates = resolveCandidates(request.getModel());
        return Flux.defer(() -> tryStreamCandidate(traceId, tenantId, request, candidates, 0,
                onActualTokens, new ReplyCallback(onReplyCompleted, false)));
    }

    /** 与非流式相同，缓存回调只接收主通道明确完成的普通文本。 */
    public Flux<ServerSentEvent<String>> executeChatStream(String traceId,
                                                           Long tenantId,
                                                           ChatCompletionRequest request,
                                                           IntConsumer onActualTokens,
                                                           Consumer<String> onCacheableReply,
                                                           List<ProviderChannelConfig> candidates) {
        return Flux.defer(() -> tryStreamCandidate(traceId, tenantId, request, candidates, 0,
                onActualTokens, new ReplyCallback(onCacheableReply, true)));
    }

    public Mono<EmbeddingResponse> executeEmbeddings(String traceId,
                                                     Long tenantId,
                                                     EmbeddingRequest request,
                                                     IntConsumer onActualTokens) {
        return executeEmbeddings(traceId, tenantId, request, onActualTokens, resolveCandidates(request.getModel()));
    }

    public Mono<EmbeddingResponse> executeEmbeddings(String traceId,
                                                     Long tenantId,
                                                     EmbeddingRequest request,
                                                     IntConsumer onActualTokens,
                                                     List<ProviderChannelConfig> candidates) {
        return tryEmbeddingCandidate(traceId, tenantId, request, candidates, 0, onActualTokens);
    }

    private record ReplyCallback(Consumer<String> consumer, boolean cacheOnly) {
        void accept(String text, boolean cacheable) {
            if (consumer != null && (!cacheOnly || (cacheable && !text.isBlank()))) {
                consumer.accept(text);
            }
        }
    }

    private static GatewayException emptyResponse() {
        return new GatewayException(502, "EMPTY_UPSTREAM_RESPONSE", "Upstream returned an empty response");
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
                .filter(resp -> resp.getData() != null && !resp.getData().isEmpty()
                        && resp.getData().stream().allMatch(item -> item != null && item.wireEmbedding() != null))
                .switchIfEmpty(Mono.error(ResilientLlmOrchestrator::emptyResponse))
                .transformDeferred(CircuitBreakerOperator.of(cb))
                .doOnNext(resp -> {
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    // Embeddings 只有输入 Token，优先使用上游报告的总数。
                    Usage usage = resp.getUsage();
                    int promptTokens = usage == null ? 0 : count(usage.getTotalTokens());
                    if (promptTokens == 0 && usage != null) promptTokens = count(usage.getPromptTokens());
                    if (promptTokens > 0) {
                        onActualTokens.accept(promptTokens);
                    }
                    BigDecimal cost = AsyncCallEventPublisher.calculateCost(channel, promptTokens, 0);
                    publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                            200, false, totalMs, totalMs, promptTokens, 0, cost, false, null, Instant.now()));
                    log.info("[traceId={}] Embeddings succeeded | model={} -> channel={} | total={}ms | tokens={}",
                            traceId, request.getModel(), channel.getChannelName(), totalMs, promptTokens);
                })
                .onErrorResume(ex -> {
                    if (index + 1 < candidates.size() && isRetryableForFailover(ex)) {
                        log.warn("[traceId={}] Embedding channel [{}] failed ({}), failing over to [{}]",
                                traceId, channel.getChannelName(), ex.getMessage(), candidates.get(index + 1).getChannelName());
                        return tryEmbeddingCandidate(traceId, tenantId, request, candidates, index + 1, onActualTokens);
                    }
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    GatewayException finalErr = wrapFinalError(ex);
                    publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                            finalErr.getHttpStatus(), false, -1, totalMs, 0, 0, BigDecimal.ZERO, false,
                            finalErr.getMessage(), Instant.now(), LlmCallEvent.Stage.UPSTREAM, finalErr.getErrorCode()));
                    return Mono.error(finalErr);
                });
    }

    private Mono<ChatCompletionResponse> tryChatCandidate(String traceId,
                                                          Long tenantId,
                                                          ChatCompletionRequest request,
                                                          List<ProviderChannelConfig> candidates,
                                                          int index,
                                                          IntConsumer onActualTokens,
                                                          ReplyCallback onReplyCompleted) {
        ProviderChannelConfig channel = candidates.get(index);
        LlmProviderAdapter adapter = providerRegistry.getAdapter(channel.getProviderType());
        CircuitBreaker cb = circuitBreakerRegistry.circuitBreaker("channel-" + channel.getChannelName());
        long startNanos = System.nanoTime();

        return adapter.chatCompletion(channel, request)
                // 内容过滤等明确的终止结果可能没有 message，不能因此换通道重试。
                .filter(resp -> resp.getChoices() != null && !resp.getChoices().isEmpty()
                        && resp.getChoices().stream().allMatch(choice -> choice != null
                        && (choice.getMessage() != null || "content_filter".equals(choice.getFinishReason()))))
                .switchIfEmpty(Mono.error(ResilientLlmOrchestrator::emptyResponse))
                .transformDeferred(CircuitBreakerOperator.of(cb))
                .doOnNext(resp -> {
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    var usage = reportedUsage(request, resp.getUsage());
                    usage.reconcile(onActualTokens);
                    var choice = resp.getChoices().getFirst();
                    var msg = choice.getMessage();
                    if (msg != null && msg.getContent() != null) {
                        boolean cacheable = index == 0 && dynamicRouter.isPrimary(request.getModel(), channel.getChannelName())
                                && resp.getChoices().size() == 1 && "stop".equals(choice.getFinishReason())
                                && (msg.getRole() == null || "assistant".equals(msg.getRole()))
                                && msg.getName() == null && msg.getReasoningContent() == null
                                && msg.getToolCalls() == null && msg.getToolCallId() == null;
                        onReplyCompleted.accept(msg.getContent(), cacheable);
                    }

                    publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                            200, false, totalMs, totalMs, usage.prompt(), usage.completion(), usage.cost(channel),
                            false, null, Instant.now()));

                    log.info("[traceId={}] Chat succeeded | model={} -> channel={} | total={}ms | tokens={} ({})",
                            traceId, request.getModel(), channel.getChannelName(), totalMs, usage.total(), usage.source());
                })
                .onErrorResume(ex -> {
                    if (index + 1 < candidates.size() && isRetryableForFailover(ex)) {
                        log.warn("[traceId={}] Channel [{}] failed ({}), failing over to [{}]",
                                traceId, channel.getChannelName(), ex.getMessage(), candidates.get(index + 1).getChannelName());
                        return tryChatCandidate(traceId, tenantId, request, candidates, index + 1, onActualTokens, onReplyCompleted);
                    }
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    GatewayException finalErr = wrapFinalError(ex);
                    publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                            finalErr.getHttpStatus(), false, -1, totalMs, 0, 0, BigDecimal.ZERO, false,
                            finalErr.getMessage(), Instant.now(), LlmCallEvent.Stage.UPSTREAM, finalErr.getErrorCode()));
                    return Mono.error(finalErr);
                });
    }

    private Flux<ServerSentEvent<String>> tryStreamCandidate(String traceId,
                                                             Long tenantId,
                                                             ChatCompletionRequest request,
                                                             List<ProviderChannelConfig> candidates,
                                                             int index,
                                                             IntConsumer onActualTokens,
                                                             ReplyCallback onReplyCompleted) {
        ProviderChannelConfig channel = candidates.get(index);
        LlmProviderAdapter adapter = providerRegistry.getAdapter(channel.getProviderType());
        CircuitBreaker cb = circuitBreakerRegistry.circuitBreaker("channel-" + channel.getChannelName());
        long startNanos = System.nanoTime();

        StreamState state = new StreamState();
        var stream = adapter.chatCompletionStream(channel, request)
                // finish_reason 后还可能收到 usage，只有 [DONE] 能直接结束传输。
                .takeUntil(ResilientLlmOrchestrator::isDone)
                .concatMapIterable(state::accept);
        int timeoutMs = dynamicRouter.firstTokenTimeoutMs(request.getModel());
        if (timeoutMs > 0) {
            // accept 在首个有效增量前暂扣角色帧并忽略心跳。首字后仅由适配器控制通道超时。
            stream = stream.timeout(Mono.delay(Duration.ofMillis(timeoutMs)));
        }
        return stream
                .doOnNext(event -> state.committed = true)
                .concatWith(Flux.defer(() -> state.terminated
                        ? Flux.empty()
                        : Flux.error(new GatewayException(502, "INCOMPLETE_STREAM",
                                "Upstream ended without finish_reason or [DONE]"))))
                .transformDeferred(CircuitBreakerOperator.of(cb))
                .doOnComplete(() -> {
                    if (!state.settled.compareAndSet(false, true)) return;
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    long ttftMs = state.firstTokenNanos > 0 ? (state.firstTokenNanos - startNanos) / 1_000_000 : -1;
                    var usage = state.usage(request, false);
                    usage.reconcile(onActualTokens);
                    if (!state.reply.isEmpty()) {
                        boolean cacheable = index == 0 && dynamicRouter.isPrimary(request.getModel(), channel.getChannelName())
                                && state.plainText && state.stopped;
                        onReplyCompleted.accept(state.reply.toString(), cacheable);
                    }

                    publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                            200, true, ttftMs, totalMs, usage.prompt(), usage.completion(), usage.cost(channel),
                            false, null, Instant.now()));

                    log.info("[traceId={}] Stream succeeded | model={} -> channel={} | ttft={}ms | total={}ms | tokens={} ({})",
                            traceId, request.getModel(), channel.getChannelName(), ttftMs, totalMs, usage.total(), usage.source());
                })
                .doFinally(signal -> {
                    // 先向上游传播取消，再结算。取消线程可能与最后一个 onNext 并发。
                    if (signal != SignalType.CANCEL || !state.settled.compareAndSet(false, true)) return;
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    var usage = state.usage(request, true);
                    usage.reconcile(onActualTokens);
                    long ttftMs = state.firstTokenNanos > 0 ? (state.firstTokenNanos - startNanos) / 1_000_000 : -1;
                    publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                            499, true, ttftMs, totalMs, usage.prompt(), usage.completion(),
                            usage.cost(channel),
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
                    // 只有最终通道结算，异常 EOF 也要使用已收到的 usage。
                    var usage = state.usage(request, false);
                    usage.reconcile(onActualTokens);
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    long ttftMs = state.firstTokenNanos > 0 ? (state.firstTokenNanos - startNanos) / 1_000_000 : -1;
                    if (state.committed) {
                        log.error("[traceId={}] Mid-stream failure on [{}] after first token emitted; skipping failover to avoid corrupted output: {}",
                                traceId, channel.getChannelName(), ex.getMessage());
                        publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                                502, true, ttftMs, totalMs, usage.prompt(), usage.completion(), usage.cost(channel),
                                false, "MID_STREAM_ERROR: " + ex.getMessage(), Instant.now(),
                                LlmCallEvent.Stage.UPSTREAM, "MID_STREAM_ERROR"));
                        return Flux.just(ServerSentEvent.<String>builder()
                                .event("error")
                                .data("{\"error\":{\"code\":\"MID_STREAM_ERROR\",\"message\":\"Upstream interrupted mid-stream\"}}")
                                .build());
                    }
                    GatewayException finalErr = wrapFinalError(ex);
                    publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(), channel.getChannelName(),
                            finalErr.getHttpStatus(), true, -1, totalMs, usage.prompt(), usage.completion(), usage.cost(channel),
                            false, finalErr.getMessage(), Instant.now(), LlmCallEvent.Stage.UPSTREAM, finalErr.getErrorCode()));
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

    private GatewayException wrapFinalError(Throwable ex) {
        if (ex instanceof GatewayException gatewayException) {
            return gatewayException;
        }
        if (ex instanceof CallNotPermittedException) {
            return new GatewayException(503, "CIRCUIT_BREAKER_OPEN", "Upstream circuit breaker is open");
        }
        if (ex instanceof TimeoutException) {
            return new GatewayException(504, "UPSTREAM_TIMEOUT", "All upstream channels timed out");
        }
        return new GatewayException(502, "UPSTREAM_UNAVAILABLE", "All upstream channels failed: " + ex.getMessage());
    }

    private static boolean isDone(ServerSentEvent<String> event) {
        return event.data() != null && GatewayConstants.SSE_DONE.equals(event.data().trim());
    }

    private static int count(Integer tokens) {
        return tokens == null ? 0 : Math.max(0, tokens);
    }

    private record TokenUsage(int prompt, int completion, String source) {
        int total() {
            return prompt + completion;
        }

        void reconcile(IntConsumer onActualTokens) {
            if (total() > 0) onActualTokens.accept(total());
        }

        BigDecimal cost(ProviderChannelConfig channel) {
            return AsyncCallEventPublisher.calculateCost(channel, prompt, completion);
        }
    }

    // 额度与审计共用一份分项。仅有总数时估算输入占比，保证两项之和仍等于上游报告值。
    private TokenUsage reportedUsage(ChatCompletionRequest request, Usage usage) {
        if (usage == null) return new TokenUsage(0, 0, "unknown");
        int total = count(usage.getTotalTokens());
        if (total == 0) {
            return new TokenUsage(count(usage.getPromptTokens()), count(usage.getCompletionTokens()),
                    usage.getPromptTokens() == null && usage.getCompletionTokens() == null ? "unknown" : "reported");
        }
        int prompt;
        String source = "reported";
        if (usage.getPromptTokens() != null) {
            prompt = count(usage.getPromptTokens());
        } else if (usage.getCompletionTokens() != null) {
            prompt = total - count(usage.getCompletionTokens());
        } else {
            prompt = tokenEstimator.estimatePromptTokens(request);
            source = "reported-total, estimated-split";
        }
        prompt = Math.clamp(prompt, 0, total);
        return new TokenUsage(prompt, total - prompt, source);
    }

    // 每次通道尝试独立维护状态，只有最终通道结算。
    private final class StreamState {
        private final AtomicBoolean settled = new AtomicBoolean();
        private ServerSentEvent<String> pendingRole;
        private volatile boolean committed;
        private boolean terminated;
        private boolean stopped;
        private boolean plainText = true;
        private long firstTokenNanos = -1;
        private final Usage reported = new Usage();
        private final StringBuilder reply = new StringBuilder();
        private int extraTokens;

        private synchronized TokenUsage usage(ChatCompletionRequest request, boolean cancelled) {
            if (!cancelled || count(reported.getTotalTokens()) > 0
                    || (reported.getPromptTokens() != null && reported.getCompletionTokens() != null)) {
                return reportedUsage(request, reported);
            }
            int prompt = reported.getPromptTokens() == null
                    ? tokenEstimator.estimatePromptTokens(request) : count(reported.getPromptTokens());
            int completion = reported.getCompletionTokens() == null
                    ? tokenEstimator.estimateTextTokens(reply.toString()) + extraTokens : count(reported.getCompletionTokens());
            return new TokenUsage(prompt, completion, "estimated");
        }

        private synchronized List<ServerSentEvent<String>> accept(ServerSentEvent<String> event) {
            if (settled.get()) return List.of();
            String data = event.data();
            if ("error".equals(event.event())) {
                throw new GatewayException(502, "UPSTREAM_STREAM_ERROR", "Upstream sent an error event");
            }
            if (data == null || data.isBlank() || "ping".equals(event.event()) || "ping".equals(data.trim())) {
                return committed ? List.of(event) : List.of();
            }
            if (isDone(event)) {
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
                if (usage.path("prompt_tokens").isIntegralNumber()) reported.setPromptTokens(usage.get("prompt_tokens").asInt());
                if (usage.path("completion_tokens").isIntegralNumber()) reported.setCompletionTokens(usage.get("completion_tokens").asInt());
                if (usage.path("total_tokens").isIntegralNumber()) reported.setTotalTokens(usage.get("total_tokens").asInt());

                JsonNode choice = root.path("choices").path(0);
                JsonNode delta = choice.path("delta");
                String content = delta.path("content").asText("");
                plainText &= root.path("choices").size() <= 1 && choice.path("index").asInt(0) == 0
                        && "assistant".equals(delta.path("role").asText("assistant"))
                        && !delta.hasNonNull("name") && !delta.hasNonNull("tool_call_id")
                        && (!terminated || content.isEmpty());
                reply.append(content);
                // 非正文增量不能拼入回答，按片估算，避免额外存储推理文本。
                for (String key : List.of("reasoning_content", "reasoning", "refusal", "tool_calls", "function_call")) {
                    JsonNode value = delta.get(key);
                    if (value != null && !value.isNull()) {
                        plainText = false;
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
                String finishReason = choice.path("finish_reason").asText("");
                if (!finishReason.isBlank()) {
                    stopped = "stop".equals(finishReason);
                    plainText &= stopped;
                    terminated = true;
                }
                if (!committed && !generated && !terminated) {
                    // 仅保留角色帧，避免重试后混入主通道 ID 或无限积累空增量。
                    if (delta.hasNonNull("role")) {
                        pendingRole = event;
                    }
                    return List.of();
                }
            }
            if (pendingRole != null) {
                var role = pendingRole;
                pendingRole = null;
                return List.of(role, event);
            }
            return List.of(event);
        }
    }
}
