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
        if (request.hasTools()) {
            return false;
        }
        return extractUserPrompt(request) != null;
    }

    public Optional<CacheHit> lookup(ChatCompletionRequest request) {
        String prompt = extractUserPrompt(request);
        if (prompt == null) {
            return Optional.empty();
        }
        float[] queryVec = embeddingService.embed(prompt);
        double threshold = gatewayProperties.getSemanticCache().getSimilarityThreshold();
        long nowMs = System.currentTimeMillis();

        CacheEntry best = null;
        double bestScore = -1.0;

        for (CacheEntry entry : entries) {
            if (entry.expireAtMs() < nowMs) {
                entries.remove(entry);
                continue;
            }
            if (!entry.logicalModel().equals(request.getModel())) {
                continue;
            }
            double sim = cosineSimilarity(queryVec, entry.embedding());
            if (sim >= threshold && sim > bestScore) {
                bestScore = sim;
                best = entry;
            }
        }

        if (best != null) {
            log.info("Semantic cache HIT | model={} | similarity={}", request.getModel(), String.format("%.4f", bestScore));
            return Optional.of(new CacheHit(best.replyContent(), bestScore));
        }
        return Optional.empty();
    }

    public void put(ChatCompletionRequest request, String replyContent) {
        if (replyContent == null || replyContent.isBlank()) {
            return;
        }
        String prompt = extractUserPrompt(request);
        if (prompt == null) {
            return;
        }
        float[] vec = embeddingService.embed(prompt);
        long ttlMs = gatewayProperties.getSemanticCache().getTtlSeconds() * 1000L;
        int maxEntries = gatewayProperties.getSemanticCache().getMaxEntries();

        if (entries.size() >= maxEntries && !entries.isEmpty()) {
            entries.remove(0);
        }
        entries.add(new CacheEntry(
                request.getModel(),
                prompt,
                vec,
                replyContent,
                System.currentTimeMillis() + ttlMs
        ));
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
        for (int i = 0; i < cachedReply.length(); i += chunkSize) {
            slices.add(cachedReply.substring(i, Math.min(cachedReply.length(), i + chunkSize)));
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

    public void clear() {
        entries.clear();
    }

    private String extractUserPrompt(ChatCompletionRequest request) {
        for (int i = request.getMessages().size() - 1; i >= 0; i--) {
            ChatMessage msg = request.getMessages().get(i);
            if ("user".equalsIgnoreCase(msg.getRole()) && msg.getContent() != null && !msg.getContent().isBlank()) {
                return msg.getContent().trim();
            }
        }
        return null;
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

    private record CacheEntry(
            String logicalModel,
            String prompt,
            float[] embedding,
            String replyContent,
            long expireAtMs
    ) {
    }
}
