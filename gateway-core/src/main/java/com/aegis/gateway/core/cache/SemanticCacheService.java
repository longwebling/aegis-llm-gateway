package com.aegis.gateway.core.cache;

import com.aegis.gateway.common.constant.GatewayConstants;
import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatCompletionResponse;
import com.aegis.gateway.common.dto.ChatMessage;
import com.aegis.gateway.common.dto.Usage;
import com.aegis.gateway.core.config.GatewayProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

/**
 * 语义缓存服务（Semantic Cache）：
 * - 内置严格的防误命中跳过规则（仅单轮、低温度、未禁用缓存时启用）；
 * - 基于向量余弦相似度检索历史回答；
 * - 命中后支持非流式直出与模拟 SSE 流式回放（毫秒级 TTFT，0 上游 Token 成本）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SemanticCacheService {

    private final GatewayProperties gatewayProperties;
    private final EmbeddingService embeddingService;
    private final ObjectMapper objectMapper;

    private final CopyOnWriteArrayList<CacheEntry> entries = new CopyOnWriteArrayList<>();
    // 数字、运算符和代码分隔符的微小变化可能完全改变答案，不能靠调高余弦相似度区分。
    private static final Pattern EXACT_ONLY = Pattern.compile("[\\p{N}\\p{S}*/%#@{}()\\[\\]\\\\`_:-]");

    public boolean isEligible(ChatCompletionRequest request, boolean routeEnableCache, boolean noCacheHeader) {
        if (!gatewayProperties.getSemanticCache().isEnabled() || !routeEnableCache || noCacheHeader) {
            return false;
        }
        if (request == null || request.getMessages() == null || request.getMessages().isEmpty()) {
            return false;
        }
        // 规则 1：多轮对话（>2 条消息，即超出 system + 单条 user）跳过语义缓存
        if (request.getMessages().size() > 2) {
            return false;
        }
        // 规则 2：高随机性温度跳过语义缓存
        if (request.getTemperature() != null && request.getTemperature() > 0.3) {
            return false;
        }
        // 规则 3：携带 Tool Calling / Function Calling 定义的请求必须跳过语义缓存
        if (request.hasTools() || request.getToolChoice() != null) {
            return false;
        }
        List<ChatMessage> messages = request.getMessages();
        return isPlainMessage(messages.getLast(), "user")
                && (messages.size() == 1 || isPlainMessage(messages.getFirst(), "system"));
    }

    private boolean isPlainMessage(ChatMessage message, String role) {
        return message != null && role.equals(message.getRole())
                && message.getContent() != null && !message.getContent().isBlank()
                && message.getName() == null && message.getToolCallId() == null
                && message.getToolCalls() == null && message.getReasoningContent() == null;
    }

    /** 在预扣和异步调用前冻结匹配条件。只对已通过 isEligible 的请求构造。 */
    public Query prepare(ChatCompletionRequest request, RouteScope route) {
        List<ChatMessage> messages = request.getMessages();
        String prompt = messages.getLast().getContent();
        String system = messages.size() == 2 ? messages.getFirst().getContent() : null;
        String exact = EXACT_ONLY.matcher(prompt).find() ? prompt : null;
        var scope = new Scope(route, request.getModel(), system, request.getUser(), request.getMaxTokens(),
                request.getTopP(), exact);
        return new Query(scope, exact == null ? embeddingService.embed(prompt) : null);
    }

    public Optional<CacheHit> lookup(Query query) {
        if (query.scope().route().revision() != gatewayProperties.getRoutingRevision().get()) {
            return Optional.empty();
        }
        double threshold = gatewayProperties.getSemanticCache().getSimilarityThreshold();
        long nowMs = System.currentTimeMillis();

        CacheEntry best = null;
        double bestScore = -1.0;

        for (CacheEntry entry : entries) {
            if (entry.expireAtMs() <= nowMs || !entry.scope().equals(query.scope())) {
                continue;
            }
            double sim = query.scope().exactPrompt() != null ? 1.0
                    : cosineSimilarity(query.embedding(), entry.embedding());
            if (sim >= threshold && sim > bestScore) {
                bestScore = sim;
                best = entry;
            }
        }

        if (best != null) {
            log.info("Semantic cache HIT | model={} | similarity={}", query.scope().logicalModel(), bestScore);
            return Optional.of(new CacheHit(best.replyContent(), bestScore));
        }
        return Optional.empty();
    }

    public synchronized void put(Query query, String replyContent) {
        if (replyContent == null || replyContent.isBlank()) {
            return;
        }
        long ttlMs = gatewayProperties.getSemanticCache().getTtlSeconds() * 1000L;
        int maxEntries = gatewayProperties.getSemanticCache().getMaxEntries();
        if (maxEntries <= 0 || ttlMs <= 0
                || query.scope().route().revision() != gatewayProperties.getRoutingRevision().get()) {
            return;
        }
        long now = System.currentTimeMillis();
        entries.removeIf(e -> e.expireAtMs() <= now || e.scope().route().revision() != query.scope().route().revision());
        while (entries.size() >= maxEntries) {
            entries.remove(0);
        }
        entries.add(new CacheEntry(query.scope(), query.embedding(), replyContent, now + ttlMs));
    }

    public ChatCompletionResponse buildNonStreamResponse(String model, String cachedReply) {
        return ChatCompletionResponse.builder()
                .id("chatcmpl-cache-" + UUID.randomUUID().toString().substring(0, 8))
                .object("chat.completion")
                .created(Instant.now().getEpochSecond())
                .model(model)
                .choices(List.of(ChatCompletionResponse.Choice.builder()
                        .index(0)
                        .message(ChatMessage.builder().role("assistant").content(cachedReply).build())
                        .finishReason("stop")
                        .build()))
                .usage(Usage.builder().promptTokens(0).completionTokens(0).totalTokens(0).build())
                .build();
    }

    /**
     * 命中语义缓存后的模拟 SSE 流式回放（按小块切片快速吐出 + [DONE]）。
     */
    public Flux<ServerSentEvent<String>> replayAsStream(String model, String cachedReply) {
        String id = "chatcmpl-cache-" + UUID.randomUUID().toString().substring(0, 8);
        long created = Instant.now().getEpochSecond();
        int chunkSize = 8;

        List<String> slices = new java.util.ArrayList<>();
        for (int start = 0; start < cachedReply.length();) {
            int end = start;
            for (int n = 0; n < chunkSize && end < cachedReply.length(); n++) {
                end += Character.charCount(cachedReply.codePointAt(end));
            }
            slices.add(cachedReply.substring(start, end));
            start = end;
        }

        Flux<ServerSentEvent<String>> dataFlux = Flux.fromIterable(slices)
                .delayElements(Duration.ofMillis(5))
                .map(slice -> {
                    ChatCompletionResponse chunk = ChatCompletionResponse.builder()
                            .id(id)
                            .object("chat.completion.chunk")
                            .created(created)
                            .model(model)
                            .choices(List.of(ChatCompletionResponse.Choice.builder()
                                    .index(0)
                                    .delta(ChatMessage.builder().content(slice).build())
                                    .build()))
                            .build();
                    return ServerSentEvent.<String>builder().data(toJson(chunk)).build();
                });

        ChatCompletionResponse endChunk = ChatCompletionResponse.builder()
                .id(id)
                .object("chat.completion.chunk")
                .created(created)
                .model(model)
                .choices(List.of(ChatCompletionResponse.Choice.builder()
                        .index(0)
                        .delta(ChatMessage.builder().build())
                        .finishReason("stop")
                        .build()))
                .usage(Usage.builder().promptTokens(0).completionTokens(0).totalTokens(0).build())
                .build();

        return Flux.concat(
                dataFlux,
                Flux.just(
                        ServerSentEvent.<String>builder().data(toJson(endChunk)).build(),
                        ServerSentEvent.<String>builder().data(GatewayConstants.SSE_DONE).build()
                )
        );
    }

    public synchronized void clear() {
        entries.clear();
    }

    private double cosineSimilarity(float[] a, float[] b) {
        if (a.length != b.length) {
            return 0.0;
        }
        double dot = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
        }
        return dot;
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize cached SSE chunk", e);
        }
    }

    public record CacheHit(String replyContent, double similarity) {
    }

    public record RouteScope(long tenantId, long revision, String channel, String actualModel) {}

    public record Scope(RouteScope route, String logicalModel, String system, String user,
                        Integer maxTokens, Double topP, String exactPrompt) {}

    public record Query(Scope scope, float[] embedding) {}

    private record CacheEntry(Scope scope, float[] embedding, String replyContent, long expireAtMs) {}
}
