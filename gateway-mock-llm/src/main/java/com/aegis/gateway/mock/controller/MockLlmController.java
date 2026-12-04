package com.aegis.gateway.mock.controller;

import com.aegis.gateway.common.constant.GatewayConstants;
import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatCompletionResponse;
import com.aegis.gateway.common.dto.ChatMessage;
import com.aegis.gateway.common.dto.Usage;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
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
    private double errorRate;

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

    private Flux<ServerSentEvent<String>> buildStreamResponse(String id, long created, String model, String reply) {
        List<String> tokens = reply.chars().mapToObj(c -> String.valueOf((char) c)).toList();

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
