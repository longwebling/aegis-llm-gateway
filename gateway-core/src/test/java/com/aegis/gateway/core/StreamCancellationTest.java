package com.aegis.gateway.core;

import com.aegis.gateway.common.constant.GatewayConstants;
import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatCompletionResponse;
import com.aegis.gateway.common.dto.ChatMessage;
import com.aegis.gateway.core.cache.LocalHashEmbeddingService;
import com.aegis.gateway.core.cache.SemanticCacheService;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.controller.ChatCompletionController;
import com.aegis.gateway.core.guardrail.GuardrailService;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.core.ratelimit.DualRateLimiter;
import com.aegis.gateway.core.ratelimit.TokenEstimator;
import com.aegis.gateway.core.router.DynamicRouter;
import com.aegis.gateway.core.router.ResilientLlmOrchestrator;
import com.aegis.gateway.observability.event.LlmCallEvent;
import com.aegis.gateway.provider.adapter.LlmProviderAdapter;
import com.aegis.gateway.provider.adapter.ProviderRegistry;
import com.aegis.gateway.provider.model.ProviderChannelConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class StreamCancellationTest {
    private static final TokenEstimator ESTIMATOR = new TokenEstimator();
    private static final String TEXT = """
            {"choices":[{"delta":{"content":"hello world"}}]}""";
    private static final String USAGE = """
            {"choices":[],"usage":{"prompt_tokens":15,"completion_tokens":22,"total_tokens":37}}""";
    private final GatewayProperties config = new GatewayProperties();
    private final GatewayProperties.TenantConfig tenant = new GatewayProperties.TenantConfig();
    private final ChatCompletionRequest request = ChatCompletionRequest.builder()
            .model("mock").stream(true).maxTokens(100)
            .messages(List.of(ChatMessage.builder().role("user").content("Hello").build())).build();
    private final List<Integer> settlements = new ArrayList<>();
    private final List<LlmCallEvent> events = new ArrayList<>();
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private boolean failPrimary;
    private final AsyncCallEventPublisher audit = new AsyncCallEventPublisher() {
        @Override public void publish(LlmCallEvent event) {
            events.add(event);
        }
    };
    private final DualRateLimiter limiter = new DualRateLimiter(config, new StaticListableBeanFactory()
            .getBeanProvider(ReactiveStringRedisTemplate.class)) {
        @Override public Mono<Void> reconcileTpm(GatewayProperties.TenantConfig t, int reserved, int actual) {
            settlements.add(actual);
            return super.reconcileTpm(t, reserved, actual);
        }
    };

    @AfterEach
    void close() {
        audit.shutdown();
    }

    @Test
    void cancelWithBufferedTextChargesPromptAndReceivedText() {
        verifyCancellation(ESTIMATOR.estimatePromptTokens(request) + ESTIMATOR.estimateTextTokens("hello world"), TEXT);
    }

    @Test
    void cancelAfterUsageBeforeCompletionPrefersProviderTotal() {
        verifyCancellation(37, TEXT, USAGE);
    }

    @Test
    void cancelBeforeFirstFrameKeepsPromptCharge() {
        verifyCancellation(ESTIMATOR.estimatePromptTokens(request));
    }

    @Test
    void cancelWithTotalOnlyDoesNotEstimateOverReportedUsage() {
        verifyCancellation(42, TEXT, """
                {"choices":[],"usage":{"total_tokens":42}}""");
        assertEquals(42, events.getFirst().promptTokens() + events.getFirst().completionTokens());
    }

    @Test
    void cancelDuringReasoningChargesReceivedReasoning() {
        verifyCancellation(ESTIMATOR.estimatePromptTokens(request) + ESTIMATOR.estimateTextTokens("thinking"), """
                {"choices":[{"delta":{"reasoning_content":"thinking"}}]}""");
        assertTrue(events.getFirst().errorMsg().contains("estimated"));
    }

    @Test
    void cancelAfterFailoverSettlesOnlyTheActiveChannel() {
        failPrimary = true;
        verifyCancellation(37, TEXT, USAGE);
        assertEquals("test", events.getFirst().actualChannel());
        assertEquals("CLIENT_CANCELLED", events.getFirst().errorCode());
        assertEquals(15, events.getFirst().promptTokens());
        assertEquals(22, events.getFirst().completionTokens());
    }

    @Test
    void completedRequestSettlesOnlyOnce() {
        response(Flux.just(TEXT, USAGE, "[DONE]")).blockLast();
        assertEquals(List.of(37), settlements);
        assertEquals(List.of(200), events.stream().map(LlmCallEvent::httpStatus).toList());
    }

    private void verifyCancellation(int expected, String... frames) {
        // 所有已知帧同步发出后保持连接，显式取消，不触发 onComplete。
        var subscription = response(Flux.fromArray(frames).concatWith(Flux.never())).subscribe();
        subscription.dispose();
        subscription.dispose();
        assertTrue(cancelled.get());
        // 额外申请 1 个 TPM 验证真实桶余额。允许墙钟时间带来的自然补充。
        var probe = limiter.tryAcquire(tenant, 1).block();
        assertAll(
                () -> assertEquals(List.of(expected), settlements),
                () -> assertTrue(probe.remainingTpm() >= tenant.getTpmLimit() - expected - 1, probe.toString()),
                () -> assertEquals(0, probe.remainingRpm(), "取消不返还 RPM"),
                () -> assertEquals(List.of(499), events.stream().map(LlmCallEvent::httpStatus).toList()));
    }

    private Flux<?> response(Flux<String> frames) {
        config.getRateLimit().setMode("memory");
        tenant.setTenantId(1L);
        tenant.setRpmLimit(2);
        tenant.setTpmLimit(200L);
        var json = new ObjectMapper();
        var router = new DynamicRouter(config) {
            @Override public List<ProviderChannelConfig> resolveCandidateChannels(String model) {
                var active = ProviderChannelConfig.builder().channelName("test").providerType("mock").build();
                if (!failPrimary) return List.of(active);
                return List.of(ProviderChannelConfig.builder().channelName("failed").providerType("mock").build(), active);
            }
        };
        var adapter = new LlmProviderAdapter() {
            @Override public boolean supports(String type) { return true; }
            @Override public Mono<ChatCompletionResponse> chatCompletion(ProviderChannelConfig c, ChatCompletionRequest r) {
                throw new UnsupportedOperationException();
            }
            @Override public Flux<ServerSentEvent<String>> chatCompletionStream(ProviderChannelConfig c, ChatCompletionRequest r) {
                if ("failed".equals(c.getChannelName())) return Flux.error(new java.util.concurrent.TimeoutException());
                return frames.map(data -> ServerSentEvent.builder(data).build()).doOnCancel(() -> cancelled.set(true));
            }
        };
        var service = new ResilientLlmOrchestrator(router, new ProviderRegistry(List.of(adapter)),
                CircuitBreakerRegistry.ofDefaults(), json, audit, ESTIMATOR);
        var controller = new ChatCompletionController(config, new GuardrailService(),
                new SemanticCacheService(config, new LocalHashEmbeddingService(), json),
                ESTIMATOR, limiter, service, audit, json);
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/v1/chat/completions").build());
        exchange.getAttributes().put(GatewayConstants.TENANT_ATTR, tenant);
        return (Flux<?>) controller.chatCompletions(request, exchange);
    }
}
