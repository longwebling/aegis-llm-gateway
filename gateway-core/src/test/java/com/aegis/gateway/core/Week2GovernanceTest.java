package com.aegis.gateway.core;

import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatMessage;
import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.core.ratelimit.DualRateLimiter;
import com.aegis.gateway.core.ratelimit.RateLimitDecision;
import com.aegis.gateway.core.ratelimit.TokenEstimator;
import com.aegis.gateway.core.router.DynamicRouter;
import com.aegis.gateway.core.router.ResilientLlmOrchestrator;
import com.aegis.gateway.provider.adapter.LlmProviderAdapter;
import com.aegis.gateway.provider.adapter.ProviderRegistry;
import com.aegis.gateway.provider.model.ProviderChannelConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class Week2GovernanceTest {
    private static final TokenEstimator ESTIMATOR = new TokenEstimator();

    private GatewayProperties properties;
    private DualRateLimiter rateLimiter;
    private DynamicRouter dynamicRouter;

    @BeforeEach
    void setUp() {
        properties = new GatewayProperties();
        properties.getRateLimit().setMode("memory");
        properties.getRateLimit().setEnabled(true);

        ProviderChannelConfig expensivePrimary = ProviderChannelConfig.builder()
                .channelName("primary-ch")
                .providerType("stub")
                .actualModel("model-a")
                .inputPricePer1k(new BigDecimal("0.010"))
                .outputPricePer1k(new BigDecimal("0.020"))
                .weight(100)
                .build();

        ProviderChannelConfig cheapPrimary = ProviderChannelConfig.builder()
                .channelName("cheap-ch")
                .providerType("stub")
                .actualModel("model-b")
                .inputPricePer1k(new BigDecimal("0.001"))
                .outputPricePer1k(new BigDecimal("0.002"))
                .weight(100)
                .build();

        ProviderChannelConfig fallback = ProviderChannelConfig.builder()
                .channelName("fallback-ch")
                .providerType("stub")
                .actualModel("model-fallback")
                .inputPricePer1k(new BigDecimal("0.005"))
                .outputPricePer1k(new BigDecimal("0.005"))
                .weight(50)
                .build();

        properties.setChannels(Map.of(
                "primary-ch", expensivePrimary,
                "cheap-ch", cheapPrimary,
                "fallback-ch", fallback
        ));

        properties.setRoutes(Map.of(
                "cost-route", GatewayProperties.RouteRuleConfig.builder()
                        .strategy("COST")
                        .primaryChannels(List.of("primary-ch", "cheap-ch"))
                        .fallbackChannels(List.of("fallback-ch"))
                        .build(),
                "failover-route", GatewayProperties.RouteRuleConfig.builder()
                        .strategy("WEIGHT")
                        .primaryChannels(List.of("primary-ch"))
                        .fallbackChannels(List.of("fallback-ch"))
                        .build()
        ));

        @SuppressWarnings("unchecked")
        ObjectProvider<ReactiveStringRedisTemplate> emptyRedis = mock(ObjectProvider.class);
        when(emptyRedis.getIfAvailable()).thenReturn(null);

        rateLimiter = new DualRateLimiter(properties, emptyRedis);
        dynamicRouter = new DynamicRouter(properties);
    }

    @Test
    void tokenEstimatorCalculatesPromptAndPreDeductTokens() {
        TokenEstimator estimator = new TokenEstimator();
        ChatCompletionRequest req = ChatCompletionRequest.builder()
                .model("cost-route")
                .messages(List.of(ChatMessage.builder().role("user").content("Hello Aegis Gateway!").build()))
                .maxTokens(128)
                .build();

        int promptTokens = estimator.estimatePromptTokens(req);
        int totalPreDeduct = estimator.estimateTotalPreDeductTokens(req, 256);
        assertTrue(promptTokens > 0);
        assertEquals(promptTokens + 128, totalPreDeduct);
    }

    @Test
    void dualRateLimiterEnforcesRpmTpmAndReconcilesRefund() {
        GatewayProperties.TenantConfig tenant = GatewayProperties.TenantConfig.builder()
                .tenantId(99L)
                .name("test-tenant")
                .rpmLimit(2)
                .tpmLimit(500L)
                .build();

        // 1st request: pre-deduct 400 tokens -> allowed (remaining rpm=1, tpm=100)
        RateLimitDecision d1 = rateLimiter.tryAcquire(tenant, 400).block();
        assertNotNull(d1);
        assertTrue(d1.allowed());

        // 2nd request: asks for 200 tokens -> rejected due to TPM
        RateLimitDecision d2 = rateLimiter.tryAcquire(tenant, 200).block();
        assertNotNull(d2);
        assertFalse(d2.allowed());
        assertEquals("TPM_LIMIT_EXCEEDED", d2.reason());

        // Reconcile 1st request: actual was only 100 tokens -> refunds 300 tokens!
        rateLimiter.reconcileTpm(tenant, 400, 100).block();

        // Now 2nd request with 200 tokens succeeds!
        RateLimitDecision d3 = rateLimiter.tryAcquire(tenant, 200).block();
        assertNotNull(d3);
        assertTrue(d3.allowed());

        // 3rd request exceeds RPM (limit=2)
        RateLimitDecision d4 = rateLimiter.tryAcquire(tenant, 10).block();
        assertNotNull(d4);
        assertFalse(d4.allowed());
        assertEquals("RPM_LIMIT_EXCEEDED", d4.reason());
    }

    @Test
    void costStrategyOrdersCheapestPrimaryFirst() {
        List<ProviderChannelConfig> candidates = dynamicRouter.resolveCandidateChannels("cost-route");
        assertEquals(3, candidates.size());
        assertEquals("cheap-ch", candidates.get(0).getChannelName());
        assertEquals("primary-ch", candidates.get(1).getChannelName());
        assertEquals("fallback-ch", candidates.get(2).getChannelName());
    }

    @Test
    void streamFailsOverBeforeFirstTokenWhenPrimaryReturns429() {
        LlmProviderAdapter stubAdapter = new LlmProviderAdapter() {
            @Override
            public boolean supports(String providerType) {
                return "stub".equals(providerType);
            }

            @Override
            public Mono<com.aegis.gateway.common.dto.ChatCompletionResponse> chatCompletion(
                    ProviderChannelConfig channel, ChatCompletionRequest request) {
                return Mono.empty();
            }

            @Override
            public Flux<ServerSentEvent<String>> chatCompletionStream(
                    ProviderChannelConfig channel, ChatCompletionRequest request) {
                if ("primary-ch".equals(channel.getChannelName())) {
                    return Flux.error(new GatewayException(429, "UPSTREAM_429", "Primary rate limited"));
                }
                return Flux.just(
                        ServerSentEvent.<String>builder().data("{\"choices\":[{\"delta\":{\"content\":\"from-fallback\"}}]}").build(),
                        ServerSentEvent.<String>builder().data("{\"usage\":{\"total_tokens\":42}}").build(),
                        ServerSentEvent.<String>builder().data("[DONE]").build()
                );
            }
        };

        ResilientLlmOrchestrator orchestrator = new ResilientLlmOrchestrator(
                dynamicRouter,
                new ProviderRegistry(List.of(stubAdapter)),
                CircuitBreakerRegistry.ofDefaults(),
                new ObjectMapper(),
                new AsyncCallEventPublisher(), ESTIMATOR
        );

        ChatCompletionRequest req = ChatCompletionRequest.builder()
                .model("failover-route")
                .stream(true)
                .messages(List.of(ChatMessage.builder().role("user").content("hi").build()))
                .build();

        AtomicInteger reportedTokens = new AtomicInteger(0);
        StepVerifier.create(orchestrator.executeChatStream("trace-1", req, reportedTokens::set))
                .expectNextMatches(sse -> sse.data() != null && sse.data().contains("from-fallback"))
                .expectNextMatches(sse -> sse.data() != null && sse.data().contains("42"))
                .expectNextMatches(sse -> "[DONE]".equals(sse.data()))
                .verifyComplete();

        assertEquals(42, reportedTokens.get());
    }

    @Test
    void streamDoesNotFailOverAfterFirstTokenEmitted() {
        AtomicInteger fallbackCalls = new AtomicInteger(0);
        LlmProviderAdapter stubAdapter = new LlmProviderAdapter() {
            @Override
            public boolean supports(String providerType) {
                return "stub".equals(providerType);
            }

            @Override
            public Mono<com.aegis.gateway.common.dto.ChatCompletionResponse> chatCompletion(
                    ProviderChannelConfig channel, ChatCompletionRequest request) {
                return Mono.empty();
            }

            @Override
            public Flux<ServerSentEvent<String>> chatCompletionStream(
                    ProviderChannelConfig channel, ChatCompletionRequest request) {
                if ("primary-ch".equals(channel.getChannelName())) {
                    return Flux.concat(
                            Flux.just(ServerSentEvent.<String>builder().data("{\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}").build()),
                            Flux.error(new GatewayException(502, "MID_STREAM_BREAK", "Upstream dropped"))
                    );
                }
                fallbackCalls.incrementAndGet();
                return Flux.just(ServerSentEvent.<String>builder().data("SHOULD_NOT_HAPPEN").build());
            }
        };

        ResilientLlmOrchestrator orchestrator = new ResilientLlmOrchestrator(
                dynamicRouter,
                new ProviderRegistry(List.of(stubAdapter)),
                CircuitBreakerRegistry.ofDefaults(),
                new ObjectMapper(),
                new AsyncCallEventPublisher(), ESTIMATOR
        );

        ChatCompletionRequest req = ChatCompletionRequest.builder()
                .model("failover-route")
                .stream(true)
                .messages(List.of(ChatMessage.builder().role("user").content("hi").build()))
                .build();

        StepVerifier.create(orchestrator.executeChatStream("trace-2", req, t -> {}))
                .expectNextMatches(sse -> sse.data() != null && sse.data().contains("partial"))
                .expectNextMatches(sse -> "error".equals(sse.event()) && sse.data() != null && sse.data().contains("MID_STREAM_ERROR"))
                .verifyComplete();

        assertEquals(0, fallbackCalls.get(), "Must NOT switch to fallback after first token was already emitted");
    }
}
