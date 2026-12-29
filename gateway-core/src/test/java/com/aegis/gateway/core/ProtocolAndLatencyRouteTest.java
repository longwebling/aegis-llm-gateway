package com.aegis.gateway.core;

import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatCompletionResponse;
import com.aegis.gateway.common.dto.ChatMessage;
import com.aegis.gateway.common.dto.EmbeddingRequest;
import com.aegis.gateway.common.dto.EmbeddingResponse;
import com.aegis.gateway.common.dto.Usage;
import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.core.cache.LocalHashEmbeddingService;
import com.aegis.gateway.core.cache.SemanticCacheService;
import com.aegis.gateway.core.ratelimit.TokenEstimator;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.guardrail.GuardrailService;
import com.aegis.gateway.core.guardrail.StreamingPiiRedactor;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.core.router.DynamicRouter;
import com.aegis.gateway.core.router.ResilientLlmOrchestrator;
import com.aegis.gateway.observability.event.LlmCallEvent;
import com.aegis.gateway.provider.adapter.LlmProviderAdapter;
import com.aegis.gateway.provider.adapter.OpenAiCompatibleAdapter;
import com.aegis.gateway.provider.adapter.ProviderRegistry;
import com.aegis.gateway.provider.model.ProviderChannelConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ProtocolAndLatencyRouteTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void toolCallingAndReasoningContentRoundTripJsonCleanly() throws Exception {
        String rawJson = """
                {
                  "model": "reasoning-pro",
                  "stream": true,
                  "messages": [
                    {"role": "user", "content": "查一下订单1001"},
                    {
                      "role": "assistant",
                      "reasoning_content": "先调用订单查询工具",
                      "tool_calls": [{"id": "call_1", "type": "function", "function": {"name": "queryOrder", "arguments": "{\\"id\\":1001}"}}]
                    },
                    {"role": "tool", "tool_call_id": "call_1", "content": "{\\"status\\":\\"PAID\\"}"}
                  ],
                  "tools": [{"type": "function", "function": {"name": "queryOrder"}}],
                  "tool_choice": "auto"
                }
                """;

        ChatCompletionRequest req = objectMapper.readValue(rawJson, ChatCompletionRequest.class);
        assertTrue(req.hasTools());
        assertEquals("auto", req.getToolChoice());
        assertEquals("先调用订单查询工具", req.getMessages().get(1).getReasoningContent());
        assertEquals(1, req.getMessages().get(1).getToolCalls().size());
        assertEquals("call_1", req.getMessages().get(2).getToolCallId());

        String serialized = objectMapper.writeValueAsString(req);
        assertTrue(serialized.contains("\"tool_calls\""));
        assertTrue(serialized.contains("\"tool_call_id\""));
        assertTrue(serialized.contains("\"reasoning_content\""));
        assertTrue(serialized.contains("\"tool_choice\""));
    }

    @Test
    void adapterForwardsToolsAndAutoInjectsStreamIncludeUsage() {
        OpenAiCompatibleAdapter adapter = new OpenAiCompatibleAdapter(WebClient.builder());
        ChatCompletionRequest origin = ChatCompletionRequest.builder()
                .model("reasoning-pro")
                .stream(true)
                .messages(List.of(ChatMessage.builder().role("user").content("hi").build()))
                .tools(List.of(Map.of("type", "function", "function", Map.of("name", "ping"))))
                .toolChoice("required")
                .build();

        ChatCompletionRequest upstreamStream = adapter.buildUpstreamChatRequest(origin, "deepseek-v4-pro", true);
        assertEquals("deepseek-v4-pro", upstreamStream.getModel());
        assertTrue(upstreamStream.hasTools());
        assertEquals("required", upstreamStream.getToolChoice());
        assertNotNull(upstreamStream.getStreamOptions());
        assertEquals(Boolean.TRUE, upstreamStream.getStreamOptions().get("include_usage"));

        // 若调用方显式指定 include_usage=false，应尊重调用方配置
        origin.setStreamOptions(Map.of("include_usage", false));
        ChatCompletionRequest explicitFalse = adapter.buildUpstreamChatRequest(origin, "deepseek-v4-pro", true);
        assertEquals(Boolean.FALSE, explicitFalse.getStreamOptions().get("include_usage"));
    }

    @Test
    void semanticCacheSkipsRequestsCarryingTools() {
        GatewayProperties props = new GatewayProperties();
        SemanticCacheService cacheService = new SemanticCacheService(props, new LocalHashEmbeddingService(), objectMapper);

        ChatCompletionRequest toolReq = ChatCompletionRequest.builder()
                .model("reasoning-pro")
                .temperature(0.1)
                .messages(List.of(ChatMessage.builder().role("user").content("查询今天北京天气").build()))
                .tools(List.of(Map.of("type", "function", "function", Map.of("name", "getWeather"))))
                .build();

        assertFalse(cacheService.isEligible(toolReq, true, false), "Tool calling requests must always skip semantic cache");
    }

    @Test
    void latencyStrategyRoutesByRealTimeObservedLatency() {
        GatewayProperties props = new GatewayProperties();
        props.setChannels(Map.of(
                "slow-ch", ProviderChannelConfig.builder().channelName("slow-ch").providerType("stub").build(),
                "fast-ch", ProviderChannelConfig.builder().channelName("fast-ch").providerType("stub").build(),
                "cold-ch", ProviderChannelConfig.builder().channelName("cold-ch").providerType("stub").build()
        ));
        props.setRoutes(Map.of(
                "lat-route", GatewayProperties.RouteRuleConfig.builder()
                        .strategy("LATENCY")
                        .primaryChannels(List.of("slow-ch", "fast-ch", "cold-ch"))
                        .build()
        ));

        AsyncCallEventPublisher publisher = new AsyncCallEventPublisher();
        publisher.getMetricsStore().record(new LlmCallEvent(
                "t1", 1L, "lat-route", "slow-ch", 200, false, 800, 800, 10, 10, BigDecimal.ZERO, false, null, Instant.now()));
        publisher.getMetricsStore().record(new LlmCallEvent(
                "t2", 1L, "lat-route", "fast-ch", 200, false, 120, 120, 10, 10, BigDecimal.ZERO, false, null, Instant.now()));

        DynamicRouter router = new DynamicRouter(props, publisher);

        // 冷启动通道优先探针（0ms），其次为实测最快的 fast-ch（120ms），最后为 slow-ch（800ms）
        List<ProviderChannelConfig> firstOrder = router.resolveCandidateChannels("lat-route");
        assertEquals(List.of("cold-ch", "fast-ch", "slow-ch"),
                firstOrder.stream().map(ProviderChannelConfig::getChannelName).toList());

        // 当 cold-ch 有了 450ms 延迟样本后，应自动按 120ms < 450ms < 800ms 排序
        publisher.getMetricsStore().record(new LlmCallEvent(
                "t3", 1L, "lat-route", "cold-ch", 200, false, 450, 450, 10, 10, BigDecimal.ZERO, false, null, Instant.now()));

        List<ProviderChannelConfig> secondOrder = router.resolveCandidateChannels("lat-route");
        assertEquals(List.of("fast-ch", "cold-ch", "slow-ch"),
                secondOrder.stream().map(ProviderChannelConfig::getChannelName).toList());
    }

    @Test
    void embeddingsOrchestratorFailsOverAndReportsUsage() {
        GatewayProperties props = new GatewayProperties();
        props.setChannels(Map.of(
                "emb-primary", ProviderChannelConfig.builder().channelName("emb-primary").providerType("stub").build(),
                "emb-fallback", ProviderChannelConfig.builder().channelName("emb-fallback").providerType("stub").build()
        ));
        props.setRoutes(Map.of(
                "embedding-default", GatewayProperties.RouteRuleConfig.builder()
                        .strategy("LATENCY")
                        .primaryChannels(List.of("emb-primary"))
                        .fallbackChannels(List.of("emb-fallback"))
                        .build()
        ));

        LlmProviderAdapter stubAdapter = new LlmProviderAdapter() {
            @Override
            public boolean supports(String providerType) {
                return "stub".equals(providerType);
            }

            @Override
            public Mono<ChatCompletionResponse> chatCompletion(ProviderChannelConfig channel, ChatCompletionRequest request) {
                return Mono.empty();
            }

            @Override
            public Flux<ServerSentEvent<String>> chatCompletionStream(ProviderChannelConfig channel, ChatCompletionRequest request) {
                return Flux.empty();
            }

            @Override
            public Mono<EmbeddingResponse> embeddings(ProviderChannelConfig channel, EmbeddingRequest request) {
                if ("emb-primary".equals(channel.getChannelName())) {
                    return Mono.error(new GatewayException(429, "UPSTREAM_429", "Embedding primary rate limited"));
                }
                return Mono.just(EmbeddingResponse.builder()
                        .object("list")
                        .model("mock-emb")
                        .data(List.of(EmbeddingResponse.EmbeddingData.builder()
                                .object("embedding")
                                .index(0)
                                .embedding(List.of(0.1, 0.2, 0.3))
                                .build()))
                        .usage(Usage.builder().promptTokens(15).totalTokens(15).build())
                        .build());
            }
        };

        AsyncCallEventPublisher publisher = new AsyncCallEventPublisher();
        ResilientLlmOrchestrator orchestrator = new ResilientLlmOrchestrator(
                new DynamicRouter(props, publisher),
                new ProviderRegistry(List.of(stubAdapter)),
                CircuitBreakerRegistry.ofDefaults(),
                objectMapper,
                publisher, new TokenEstimator()
        );

        AtomicInteger reportedTokens = new AtomicInteger(0);
        EmbeddingRequest req = EmbeddingRequest.builder().model("embedding-default").input("Aegis Gateway").build();

        StepVerifier.create(orchestrator.executeEmbeddings("trace-emb-1", 1L, req, reportedTokens::set))
                .expectNextMatches(resp -> resp.getData() != null && resp.getData().size() == 1
                        && resp.getData().get(0).getEmbedding().size() == 3)
                .verifyComplete();

        assertEquals(15, reportedTokens.get());
    }

    @Test
    void streamingPiiRedactorPassesThroughReasoningContentAndToolCallDeltas() {
        Flux<ServerSentEvent<String>> upstream = Flux.just(
                ServerSentEvent.<String>builder()
                        .data("{\"id\":\"1\",\"choices\":[{\"index\":0,\"delta\":{\"reasoning_content\":\"正在思考\"}}]}")
                        .build(),
                ServerSentEvent.<String>builder()
                        .data("{\"id\":\"1\",\"choices\":[{\"index\":0,\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\"}]}}]}")
                        .build(),
                ServerSentEvent.<String>builder()
                        .data("{\"id\":\"1\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"联系13812345678\"}}]}")
                        .build(),
                ServerSentEvent.<String>builder()
                        .data("{\"id\":\"1\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}")
                        .build(),
                ServerSentEvent.<String>builder().data("[DONE]").build()
        );

        StreamingPiiRedactor redactor = new StreamingPiiRedactor(new GuardrailService(), objectMapper, 24, 128);
        List<ServerSentEvent<String>> out = redactor.apply(upstream).collectList().block();
        assertNotNull(out);
        String joined = out.stream().map(ServerSentEvent::data).reduce("", String::concat);
        assertTrue(joined.contains("正在思考"), "reasoning_content must pass through intact");
        assertTrue(joined.contains("call_1"), "tool_calls must pass through intact");
        assertTrue(joined.contains("138****5678"), "content PII must still be redacted");
    }
}
