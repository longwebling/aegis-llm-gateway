package com.aegis.gateway.core;

import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatCompletionResponse;
import com.aegis.gateway.common.dto.ChatMessage;
import com.aegis.gateway.common.dto.EmbeddingRequest;
import com.aegis.gateway.common.dto.EmbeddingResponse;
import com.aegis.gateway.common.dto.Usage;
import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Timeout(10)
class OrchestratorBoundaryTest {
    private static final TokenEstimator ESTIMATOR = new TokenEstimator();
    private static final ServerSentEvent<String> TEXT = ServerSentEvent.builder("""
            {"choices":[{"delta":{"content":"reply"},"finish_reason":"stop"}]}""").build();
    private static final ServerSentEvent<String> DONE = ServerSentEvent.builder("[DONE]").build();
    private final ProviderChannelConfig primary = ProviderChannelConfig.builder().channelName("primary").providerType("test").build();
    private final ProviderChannelConfig backup = ProviderChannelConfig.builder().channelName("backup").providerType("test").build();
    private final LlmProviderAdapter adapter = mock(LlmProviderAdapter.class);
    private final ChatCompletionRequest request = ChatCompletionRequest.builder().model("m")
            .messages(List.of(ChatMessage.builder().role("user").content("hello").build())).build();
    private final List<Integer> settlements = new ArrayList<>();
    private final List<String> cached = new ArrayList<>();
    private final List<LlmCallEvent> events = new ArrayList<>();
    private final AsyncCallEventPublisher audit = new AsyncCallEventPublisher() {
        @Override public void publish(LlmCallEvent event) { events.add(event); }
    };
    private ResilientLlmOrchestrator service;

    @BeforeEach
    void setup() {
        var config = new GatewayProperties();
        config.setChannels(Map.of("primary", primary, "backup", backup));
        config.getRoutes().put("m", GatewayProperties.RouteRuleConfig.builder()
                .primaryChannels(List.of("primary")).fallbackChannels(List.of("backup")).timeoutMs(100).build());
        when(adapter.supports("test")).thenReturn(true);
        service = new ResilientLlmOrchestrator(new DynamicRouter(config), new ProviderRegistry(List.of(adapter)),
                CircuitBreakerRegistry.ofDefaults(), new ObjectMapper(), audit, ESTIMATOR);
    }

    @AfterEach
    void shutdown() {
        audit.shutdown();
    }

    private Flux<ServerSentEvent<String>> stream() {
        return service.executeChatStream("trace", 1L, request, settlements::add, cached::add, service.resolveCandidates("m"));
    }

    @Test
    void roleAndHeartbeatDoNotRestartFirstTokenBudgetOrLeakIntoBackup() {
        var role = ServerSentEvent.builder("""
                {"choices":[{"delta":{"role":"assistant","content":""}}]}""").build();
        var ping = ServerSentEvent.<String>builder().comment("ping").build();
        when(adapter.chatCompletionStream(primary, request)).thenAnswer(ignored ->
                Flux.just(role, ping, TEXT).delayElements(Duration.ofMillis(40)));
        when(adapter.chatCompletionStream(backup, request)).thenReturn(Flux.just(TEXT, DONE));
        StepVerifier.withVirtualTime(this::stream)
                .expectSubscription().expectNoEvent(Duration.ofMillis(99)).thenAwait(Duration.ofMillis(1))
                .expectNext(TEXT, DONE).verifyComplete();
        assertEquals("backup", events.getFirst().actualChannel());
        assertTrue(cached.isEmpty());
    }

    @Test
    void firstTokenDeadlineStopsAfterOutputAndUsageMayFollowStop() {
        var usage = ServerSentEvent.builder("""
                {"choices":[],"usage":{"prompt_tokens":10,"completion_tokens":2}}""").build();
        when(adapter.chatCompletionStream(primary, request)).thenAnswer(ignored ->
                Flux.just(TEXT).concatWith(Flux.just(usage, DONE).delaySubscription(Duration.ofSeconds(1))));
        StepVerifier.withVirtualTime(this::stream)
                .expectNext(TEXT).thenAwait(Duration.ofSeconds(1)).expectNext(usage, DONE).verifyComplete();
        assertEquals(List.of(12), settlements);
        assertEquals(List.of("reply"), cached);
    }

    @Test
    void toolDeltaBeforePlainStopAndDoneOnlyFinishAreNotCacheable() {
        var tool = ServerSentEvent.builder("""
                {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call"}]}}]}""").build();
        var unfinished = ServerSentEvent.builder("""
                {"choices":[{"delta":{"content":"reply"}}]}""").build();
        when(adapter.chatCompletionStream(primary, request)).thenReturn(Flux.just(tool, TEXT, DONE))
                .thenReturn(Flux.just(unfinished, DONE));
        stream().blockLast();
        stream().blockLast();
        assertTrue(cached.isEmpty());
    }

    @Test
    void finalFailureBeforeOutputSettlesOnlyLastChannelsKnownUsage() {
        var usage = ServerSentEvent.builder("""
                {"choices":[],"usage":{"total_tokens":15}}""").build();
        when(adapter.chatCompletionStream(primary, request)).thenReturn(Flux.just(usage));
        when(adapter.chatCompletionStream(backup, request)).thenReturn(Flux.just(usage));
        StepVerifier.create(stream()).expectError(GatewayException.class).verify();
        assertEquals(List.of(15), settlements);
        assertEquals(List.of("backup"), events.stream().map(LlmCallEvent::actualChannel).toList());
        assertEquals(15, events.getFirst().promptTokens() + events.getFirst().completionTokens());
    }

    @Test
    void allEmptyChatResponsesProduceOneBadGatewayAudit() {
        when(adapter.chatCompletion(primary, request)).thenReturn(Mono.empty());
        when(adapter.chatCompletion(backup, request)).thenReturn(Mono.empty());
        StepVerifier.create(service.executeChat("trace", request, settlements::add))
                .expectErrorMatches(ex -> ex instanceof GatewayException ge && ge.getHttpStatus() == 502).verify();
        assertEquals(List.of(502), events.stream().map(LlmCallEvent::httpStatus).toList());
        assertTrue(settlements.isEmpty());
    }

    @Test
    void nonStreamBackupPreservesTotalOnlyUsageWithoutCaching() {
        var message = ChatMessage.builder().role("assistant").content("backup").build();
        var choice = ChatCompletionResponse.Choice.builder().message(message).finishReason("stop").build();
        var answer = ChatCompletionResponse.builder().choices(List.of(choice))
                .usage(Usage.builder().totalTokens(15).build()).build();
        when(adapter.chatCompletion(primary, request)).thenReturn(Mono.empty());
        when(adapter.chatCompletion(backup, request)).thenReturn(Mono.just(answer));
        assertSame(answer, service.executeChat("trace", 1L, request, settlements::add,
                cached::add, service.resolveCandidates("m")).block());
        assertTrue(cached.isEmpty());
        assertEquals(List.of(15), settlements);
        assertEquals(15, events.getFirst().promptTokens() + events.getFirst().completionTokens());
    }

    @Test
    void emptyEmbeddingRetriesAndTotalOnlyUsageCountsAsInput() {
        var embedding = EmbeddingRequest.builder().model("m").input("test").build();
        var result = EmbeddingResponse.builder().usage(Usage.builder().totalTokens(15).build())
                .data(List.of(EmbeddingResponse.EmbeddingData.builder().embedding(List.of(0.5)).build())).build();
        when(adapter.embeddings(primary, embedding)).thenReturn(Mono.empty());
        when(adapter.embeddings(backup, embedding)).thenReturn(Mono.just(result));
        assertSame(result, service.executeEmbeddings("trace", 1L, embedding, settlements::add).block());
        assertEquals(List.of(15), settlements);
        assertEquals(15, events.getFirst().promptTokens());
        assertEquals(0, events.getFirst().completionTokens());
    }
}
