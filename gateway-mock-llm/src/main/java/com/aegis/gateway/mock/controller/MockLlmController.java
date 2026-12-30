package com.aegis.gateway.mock.controller;

import com.aegis.gateway.common.constant.GatewayConstants;
import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatCompletionResponse;
import com.aegis.gateway.common.dto.ChatMessage;
import com.aegis.gateway.common.dto.EmbeddingRequest;
import com.aegis.gateway.common.dto.EmbeddingResponse;
import com.aegis.gateway.common.dto.Usage;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 离线压测与本地联调用 Mock LLM Server：
 * 支持配置首字延迟(TTFT)、单 Token 吐字间隔与随机错误率。
 */
@Slf4j
@RestController
@RequestMapping("/v1")
@RequiredArgsConstructor
public class MockLlmController {

    private final ObjectMapper objectMapper;

    @Value("${mock.llm.ttft-ms:120}")
    private long ttftMs;

    @Value("${mock.llm.token-interval-ms:40}")
    private long tokenIntervalMs;

    @Value("${mock.llm.error-rate:0.0}")
    private volatile double errorRate;

    @GetMapping("/mock/config")
    public Mono<Map<String, Object>> getConfig() {
        return Mono.just(Map.of(
                "ttftMs", ttftMs,
                "tokenIntervalMs", tokenIntervalMs,
                "errorRate", errorRate
        ));
    }

    @PostMapping("/mock/config")
    public Mono<Map<String, Object>> updateConfig(
            @RequestParam(required = false) Long ttftMs,
            @RequestParam(required = false) Long tokenIntervalMs,
            @RequestParam(required = false) Double errorRate) {
        if (ttftMs != null && ttftMs >= 0) {
            this.ttftMs = ttftMs;
        }
        if (tokenIntervalMs != null && tokenIntervalMs >= 0) {
            this.tokenIntervalMs = tokenIntervalMs;
        }
        if (errorRate != null && errorRate >= 0.0 && errorRate <= 1.0) {
            this.errorRate = errorRate;
        }
        log.info("Updated Mock LLM config: ttftMs={}, tokenIntervalMs={}, errorRate={}",
                this.ttftMs, this.tokenIntervalMs, this.errorRate);
        return getConfig();
    }

    @PostMapping(value = "/chat/completions", produces = {MediaType.APPLICATION_JSON_VALUE, MediaType.TEXT_EVENT_STREAM_VALUE})
    public Object chatCompletions(@RequestBody ChatCompletionRequest request) {
        if (errorRate > 0 && ThreadLocalRandom.current().nextDouble() < errorRate) {
            return Mono.error(new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Mock 429 rate limit triggered"));
        }

        String id = "chatcmpl-mock-" + UUID.randomUUID().toString().substring(0, 8);
        long created = Instant.now().getEpochSecond();
        String userPrompt = request.getMessages().getLast().getContent();
        String reply = "[Aegis Mock LLM] 已收到你的请求: \"" + userPrompt + "\"。网关流式透传链路工作正常！";

        if (request.isStreamEnabled()) {
            return buildStreamResponse(id, created, request.getModel(), reply);
        }

        ChatCompletionResponse response = ChatCompletionResponse.builder()
                .id(id)
                .object("chat.completion")
                .created(created)
                .model(request.getModel())
                .choices(List.of(ChatCompletionResponse.Choice.builder()
                        .index(0)
                        .message(ChatMessage.builder().role("assistant").content(reply).build())
                        .finishReason("stop")
                        .build()))
                .usage(Usage.builder().promptTokens(20).completionTokens(30).totalTokens(50).build())
                .build();

        return Mono.just(response).delayElement(Duration.ofMillis(ttftMs));
    }

    @PostMapping(value = "/embeddings", produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<EmbeddingResponse> embeddings(@RequestBody EmbeddingRequest request) {
        if (errorRate > 0 && ThreadLocalRandom.current().nextDouble() < errorRate) {
            return Mono.error(new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Mock 429 rate limit triggered"));
        }
        List<String> inputs = new java.util.ArrayList<>();
        if (request.getInput() instanceof String s) {
            inputs.add(s);
        } else if (request.getInput() instanceof List<?> list) {
            for (Object item : list) {
                inputs.add(item == null ? "" : item.toString());
            }
        } else {
            inputs.add(String.valueOf(request.getInput()));
        }

        int dims = request.getDimensions() != null && request.getDimensions() > 0 ? Math.min(request.getDimensions(), 512) : 16;
        List<EmbeddingResponse.EmbeddingData> data = new java.util.ArrayList<>(inputs.size());
        int totalTokens = 0;
        for (int idx = 0; idx < inputs.size(); idx++) {
            String text = inputs.get(idx);
            totalTokens += Math.max(1, text.length() / 2);
            List<Double> vec = new java.util.ArrayList<>(dims);
            int seed = text.hashCode();
            for (int d = 0; d < dims; d++) {
                vec.add(Math.sin(seed * 0.001 + d) * 0.5);
            }
            var item = EmbeddingResponse.EmbeddingData.builder().object("embedding").index(idx);
            if ("base64".equals(request.getEncodingFormat())) {
                var bytes = ByteBuffer.allocate(dims * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
                vec.forEach(v -> bytes.putFloat(v.floatValue()));
                item.base64Embedding(Base64.getEncoder().encodeToString(bytes.array()));
            } else {
                item.embedding(vec);
            }
            data.add(item.build());
        }

        EmbeddingResponse resp = EmbeddingResponse.builder()
                .object("list")
                .model(request.getModel())
                .data(data)
                .usage(Usage.builder().promptTokens(totalTokens).totalTokens(totalTokens).build())
                .build();
        return Mono.just(resp).delayElement(Duration.ofMillis(Math.min(ttftMs, 50)));
    }

    private Flux<ServerSentEvent<String>> buildStreamResponse(String id, long created, String model, String reply) {
        List<String> tokens = reply.codePoints().mapToObj(Character::toString).toList();

        Flux<ServerSentEvent<String>> tokenFlux = Flux.fromIterable(tokens)
                .delayElements(Duration.ofMillis(tokenIntervalMs))
                .map(token -> {
                    ChatCompletionResponse chunk = ChatCompletionResponse.builder()
                            .id(id)
                            .object("chat.completion.chunk")
                            .created(created)
                            .model(model)
                            .choices(List.of(ChatCompletionResponse.Choice.builder()
                                    .index(0)
                                    .delta(ChatMessage.builder().content(token).build())
                                    .build()))
                            .build();
                    return ServerSentEvent.<String>builder().data(toJson(chunk)).build();
                });

        ChatCompletionResponse finalChunk = ChatCompletionResponse.builder()
                .id(id)
                .object("chat.completion.chunk")
                .created(created)
                .model(model)
                .choices(List.of(ChatCompletionResponse.Choice.builder()
                        .index(0)
                        .delta(ChatMessage.builder().build())
                        .finishReason("stop")
                        .build()))
                .usage(Usage.builder().promptTokens(20).completionTokens(tokens.size()).totalTokens(20 + tokens.size()).build())
                .build();

        Flux<ServerSentEvent<String>> tailFlux = Flux.just(
                ServerSentEvent.<String>builder().data(toJson(finalChunk)).build(),
                ServerSentEvent.<String>builder().data(GatewayConstants.SSE_DONE).build()
        );

        return Mono.delay(Duration.ofMillis(ttftMs))
                .thenMany(Flux.concat(tokenFlux, tailFlux))
                .doOnCancel(() -> log.info("Mock LLM stream cancelled by downstream (id={})", id));
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize mock chunk", e);
        }
    }
}
