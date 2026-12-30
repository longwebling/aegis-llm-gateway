package com.aegis.gateway.core;

import com.aegis.gateway.common.constant.GatewayConstants;
import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatMessage;
import com.aegis.gateway.core.cache.LocalHashEmbeddingService;
import com.aegis.gateway.core.cache.SemanticCacheService;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.controller.ChatCompletionController;
import com.aegis.gateway.core.exception.GlobalExceptionHandler;
import com.aegis.gateway.core.filter.TraceIdWebFilter;
import com.aegis.gateway.core.guardrail.GuardrailService;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.core.ratelimit.DualRateLimiter;
import com.aegis.gateway.core.ratelimit.TokenEstimator;
import com.aegis.gateway.core.router.DynamicRouter;
import com.aegis.gateway.core.router.ResilientLlmOrchestrator;
import com.aegis.gateway.observability.event.LlmCallEvent;
import com.aegis.gateway.provider.adapter.OpenAiCompatibleAdapter;
import com.aegis.gateway.provider.adapter.ProviderRegistry;
import com.aegis.gateway.provider.model.ProviderChannelConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 显式运行的边界复现，沿用 GatewayBugReproduction 的命名约定。
 * 使用内存令牌桶和本地 WebClient 响应，不访问真实上游。
 */
@Timeout(15)
class GatewayBoundaryReproduction {
    private static final TokenEstimator ESTIMATOR = new TokenEstimator();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String CHAT = "/v1/chat/completions";
    private static final String TEXT = """
            data: {"choices":[{"index":0,"delta":{"content":"abc"}}]}

            """;
    private static final String USAGE = """
            data: {"choices":[],"usage":{"prompt_tokens":12,"completion_tokens":3,"total_tokens":15}}

            """;
    private static final String DONE = "data: [DONE]\n\n";
    private final GatewayProperties config = new GatewayProperties();
    private GatewayProperties.TenantConfig tenant = GatewayProperties.TenantConfig.builder().tenantId(1L).build();
    private final List<LlmCallEvent> events = new CopyOnWriteArrayList<>();
    private final AsyncCallEventPublisher audit = new AsyncCallEventPublisher() {
        @Override public void publish(LlmCallEvent event) {
            events.add(event);
        }
    };
    private ExchangeFunction upstream = req -> answer("Hello", "stop");
    private ResilientLlmOrchestrator orchestrator;
    private WebTestClient client;

    @BeforeEach
    void setup() {
        config.getRateLimit().setMode("memory");
        for (String name : List.of("primary", "backup")) {
            config.getChannels().put(name, ProviderChannelConfig.builder().channelName(name).providerType("mock")
                    .baseUrl("http://" + name + ".invalid/v1").actualModel(name).apiKey("test").build());
        }
        config.getRoutes().put("m", GatewayProperties.RouteRuleConfig.builder()
                .primaryChannels(List.of("primary")).fallbackChannels(List.of("backup")).build());
        var adapter = new OpenAiCompatibleAdapter(WebClient.builder().exchangeFunction(req -> upstream.exchange(req)));
        orchestrator = new ResilientLlmOrchestrator(new DynamicRouter(config), new ProviderRegistry(List.of(adapter)),
                CircuitBreakerRegistry.ofDefaults(), JSON, audit, ESTIMATOR);
        var limiter = new DualRateLimiter(config, new StaticListableBeanFactory()
                .getBeanProvider(ReactiveStringRedisTemplate.class));
        var cache = new SemanticCacheService(config, new LocalHashEmbeddingService(), JSON);
        var controller = new ChatCompletionController(config, new GuardrailService(), cache,
                ESTIMATOR, limiter, orchestrator, audit, JSON);
        client = WebTestClient.bindToController(controller)
                .controllerAdvice(new GlobalExceptionHandler(audit))
                .webFilter(new TraceIdWebFilter(), (exchange, chain) -> {
                    exchange.getAttributes().put(GatewayConstants.TENANT_ATTR, tenant);
                    return chain.filter(exchange);
                }).build();
    }

    @AfterEach
    void close() {
        audit.shutdown();
    }

    private static Mono<ClientResponse> response(MediaType type, String body) {
        return Mono.just(ClientResponse.create(HttpStatus.OK).header("Content-Type", type.toString()).body(body).build());
    }

    private static Mono<ClientResponse> answer(String text, String finishReason) {
        return response(MediaType.APPLICATION_JSON, """
                {"choices":[{"index":0,"message":{"role":"assistant","content":"%s"},"finish_reason":"%s"}],
                 "usage":{"prompt_tokens":12,"completion_tokens":3,"total_tokens":15}}
                """.formatted(text, finishReason));
    }

    private static ChatCompletionRequest question(String prompt) {
        return ChatCompletionRequest.builder().model("m").temperature(0.1)
                .messages(List.of(ChatMessage.builder().role("user").content(prompt).build())).build();
    }

    private WebTestClient.ResponseSpec send(ChatCompletionRequest request) {
        return client.post().uri(CHAT).contentType(MediaType.APPLICATION_JSON).bodyValue(request).exchange();
    }

    private void expectAnswer(ChatCompletionRequest request, String content, String cacheStatus) {
        var result = send(request).expectStatus().isOk().expectBody(JsonNode.class).returnResult();
        var body = result.getResponseBody();
        assertNotNull(body, "HTTP 200 but no JSON response body");
        assertAll(body.toString(),
                () -> assertEquals(cacheStatus, result.getResponseHeaders().getFirst(GatewayConstants.CACHE_STATUS_HEADER)),
                () -> assertEquals(content, body.at("/choices/0/message/content").asText()),
                () -> assertEquals("stop", body.at("/choices/0/finish_reason").asText()));
    }

    @Test
    void sameRequestInSameTenantShouldHit() {
        expectAnswer(question("Greet me"), "Hello", "MISS");
        expectAnswer(question("Greet me"), "Hello", "HIT");
    }

    @Test
    void explicitBypassShouldReachUpstream() {
        expectAnswer(question("Greet me"), "Hello", "MISS");
        upstream = req -> answer("Hi", "stop");
        client.post().uri(CHAT).header(GatewayConstants.NO_CACHE_HEADER, "true").bodyValue(question("Greet me"))
                .exchange().expectStatus().isOk().expectHeader().valueEquals(GatewayConstants.CACHE_STATUS_HEADER, "MISS")
                .expectBody().jsonPath("$.choices[0].message.content").isEqualTo("Hi");
    }

    @Test
    void anotherTenantShouldNotReuseTheFirstReply() {
        expectAnswer(question("Greet me"), "Hello", "MISS");
        tenant = GatewayProperties.TenantConfig.builder().tenantId(2L).build();
        upstream = req -> answer("Hi", "stop");
        expectAnswer(question("Greet me"), "Hi", "MISS");
    }

    @Test
    void newSystemInstructionShouldNotReuseTheOldAnswer() {
        var request = question("Greet me");
        var user = request.getMessages().getFirst();
        request.setMessages(List.of(ChatMessage.builder().role("system").content("Reply in English").build(), user));
        expectAnswer(request, "Hello", "MISS");
        request.setMessages(List.of(ChatMessage.builder().role("system").content("Reply in French").build(), user));
        upstream = req -> answer("Bonjour", "stop");
        expectAnswer(request, "Bonjour", "MISS");
    }

    @Test
    void subtractionShouldNotHitAddition() {
        upstream = req -> answer("5", "stop");
        expectAnswer(question("2+3"), "5", "MISS");
        upstream = req -> answer("-1", "stop");
        expectAnswer(question("2-3"), "-1", "MISS");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void truncatedAnswerShouldNotBecomeCompleteOnReplay(boolean stream) {
        var request = question("Say abc def");
        request.setMaxTokens(3);
        request.setStream(stream);
        upstream = req -> stream ? response(MediaType.TEXT_EVENT_STREAM, TEXT + """
                data: {"choices":[{"delta":{},"finish_reason":"length"}]}

                """ + USAGE + DONE) : answer("abc", "length");
        String first = send(request).expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody();
        assertTrue(first.contains("length"), first);
        request.setMaxTokens(100);
        request.setStream(false);
        upstream = req -> answer("abc def", "stop");
        expectAnswer(request, "abc def", "MISS");
    }

    @Test
    void cachedStreamShouldPreserveEmojiAtSliceBoundary() throws Exception {
        String text = "1234567😀end";
        upstream = req -> answer(text, "stop");
        var request = question("Count");
        expectAnswer(request, text, "MISS");
        request.setStream(true);
        var frames = send(request).expectStatus().isOk().expectHeader().valueEquals(GatewayConstants.CACHE_STATUS_HEADER, "HIT")
                .returnResult(String.class).getResponseBody().collectList().block();
        assertEquals("[DONE]", frames.getLast());
        var visible = new StringBuilder();
        for (String frame : frames.subList(0, frames.size() - 1)) {
            visible.append(JSON.readTree(frame).at("/choices/0/delta/content").asText(""));
        }
        assertEquals(text, visible.toString());
    }

    @Test
    void nullMessageShouldBeRejectedAsBadInput() {
        client.post().uri(CHAT).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        {"model":"m","messages":[null]}""")
                .exchange().expectStatus().isBadRequest();
    }

    @Test
    void firstValidRequestFitsTheSameTokenBudget() {
        tenant.setTpmLimit(300L);
        expectAnswer(question("Hello"), "Hello", "MISS");
    }

    @Test
    void localRouteMissShouldNotConsumeTheNextCallsTokenBudget() {
        tenant.setTpmLimit(300L);
        var unknown = question("Hello");
        unknown.setModel("unknown");
        send(unknown).expectStatus().isNotFound().expectBody().jsonPath("$.error.code").isEqualTo("MODEL_ROUTE_NOT_FOUND");
        expectAnswer(question("Hello"), "Hello", "MISS");
    }

    @Test
    void emptySuccessResponseShouldFailOverInsteadOfReturningAnEmpty200() {
        upstream = req -> req.url().getHost().equals("primary.invalid")
                ? Mono.just(ClientResponse.create(HttpStatus.OK).build()) : answer("backup", "stop");
        expectAnswer(question("Hello"), "backup", "MISS");
    }

    @Test
    void serverErrorShouldFailOverToBackup() {
        upstream = req -> req.url().getHost().equals("primary.invalid")
                ? Mono.just(ClientResponse.create(HttpStatus.SERVICE_UNAVAILABLE).build()) : answer("backup", "stop");
        expectAnswer(question("Hello"), "backup", "MISS");
    }

    @Test
    void floatEmbeddingShouldSurviveTheResponseDecoder() {
        upstream = req -> response(MediaType.APPLICATION_JSON, """
                {"object":"list","model":"m","data":[{"object":"embedding","index":0,"embedding":[1.0]}],
                 "usage":{"prompt_tokens":1,"total_tokens":1}}""");
        client.post().uri("/v1/embeddings").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        {"model":"m","input":"hello","encoding_format":"float"}""")
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.data[0].embedding[0]").isEqualTo(1.0);
    }

    @Test
    void base64EmbeddingShouldSurviveTheResponseDecoder() {
        upstream = req -> response(MediaType.APPLICATION_JSON, """
                {"object":"list","model":"m","data":[{"object":"embedding","index":0,"embedding":"AACAPw=="}],
                 "usage":{"prompt_tokens":1,"total_tokens":1}}""");
        client.post().uri("/v1/embeddings").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        {"model":"m","input":"hello","encoding_format":"base64"}""")
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.data[0].embedding").isEqualTo("AACAPw==");
    }

    private ChatCompletionRequest streamRequest() {
        var request = question("Hello");
        request.setStream(true);
        return request;
    }

    @Test
    void doneShouldCompleteAndSettleEvenIfTheConnectionStaysOpen() {
        upstream = req -> {
            var buffer = DefaultDataBufferFactory.sharedInstance.wrap((TEXT + USAGE + DONE).getBytes(StandardCharsets.UTF_8));
            return Mono.just(ClientResponse.create(HttpStatus.OK).header("Content-Type", "text/event-stream")
                    .body(Flux.concat(Flux.just(buffer), Flux.never())).build());
        };
        var settlements = new ArrayList<Integer>();
        var frames = new ArrayList<ServerSentEvent<String>>();
        StepVerifier.withVirtualTime(() -> orchestrator.executeChatStream("done", streamRequest(), settlements::add)
                        .doOnNext(frames::add).then())
                .thenAwait(Duration.ofSeconds(31))
                .verifyComplete();
        assertAll(frames.toString(),
                () -> assertEquals("[DONE]", frames.getLast().data()),
                () -> assertEquals(List.of(15), settlements),
                () -> assertEquals(List.of(200), events.stream().map(LlmCallEvent::httpStatus).toList()));
    }

    @Test
    void cleanStreamWithKnownUsageSettlesExactlyOnce() {
        upstream = req -> response(MediaType.TEXT_EVENT_STREAM, TEXT + USAGE + DONE);
        var settlements = new ArrayList<Integer>();
        orchestrator.executeChatStream("normal", streamRequest(), settlements::add).blockLast();
        assertEquals(List.of(200), events.stream().map(LlmCallEvent::httpStatus).toList());
        assertEquals(List.of(15), settlements);
    }

    @Test
    void interruptedStreamWithKnownUsageShouldSettleExactlyOnce() {
        upstream = req -> response(MediaType.TEXT_EVENT_STREAM, TEXT + USAGE);
        var settlements = new ArrayList<Integer>();
        var frames = orchestrator.executeChatStream("interrupted", streamRequest(), settlements::add).collectList().block();
        assertEquals("error", frames.getLast().event());
        assertEquals(List.of(502), events.stream().map(LlmCallEvent::httpStatus).toList());
        assertEquals(List.of(15), settlements);
    }

    @Test
    void totalOnlyUsageShouldAgreeWithTheAuditRecord() {
        upstream = req -> response(MediaType.TEXT_EVENT_STREAM, TEXT + """
                data: {"choices":[],"usage":{"total_tokens":15}}

                """ + DONE);
        var settlements = new ArrayList<Integer>();
        orchestrator.executeChatStream("total", streamRequest(), settlements::add).blockLast();
        assertEquals(List.of(15), settlements);
        assertEquals(1, events.size());
        var event = events.getFirst();
        assertEquals(15, event.promptTokens() + event.completionTokens());
    }

    @ParameterizedTest
    @ValueSource(ints = {100, 30000})
    void firstTokenShouldRespectTheRouteTimeoutEvenIfChannelTimeoutIsLonger(int channelTimeout) {
        config.getRoutes().get("m").setTimeoutMs(100);
        config.getChannels().get("primary").setTimeoutMs(channelTimeout);
        upstream = req -> req.url().getHost().equals("primary.invalid")
                ? response(MediaType.TEXT_EVENT_STREAM, TEXT + DONE).delayElement(Duration.ofMillis(500))
                : response(MediaType.TEXT_EVENT_STREAM, TEXT.replace("abc", "backup") + DONE);
        StepVerifier.withVirtualTime(() -> orchestrator.executeChatStream("timeout", streamRequest(), n -> {}))
                .thenAwait(Duration.ofSeconds(1))
                .expectNextMatches(frame -> frame.data().contains("backup"))
                .expectNextMatches(frame -> frame.data().equals("[DONE]"))
                .verifyComplete();
    }

    @Test
    void truncatedReplyMustNotBeStoredEvenAtTheSameLimit() {
        var request = question("Greet me");
        request.setMaxTokens(3);
        upstream = req -> answer("abc", "length");
        send(request).expectStatus().isOk().expectBody().jsonPath("$.choices[0].finish_reason").isEqualTo("length");
        upstream = req -> answer("Hi", "stop");
        expectAnswer(request, "Hi", "MISS");
        expectAnswer(request, "Hi", "HIT");
    }

    @Test
    void changingTheOutputLimitShouldRequireANewAnswer() {
        var request = question("Greet me");
        expectAnswer(request, "Hello", "MISS");
        request.setMaxTokens(3);
        upstream = req -> answer("Hi", "stop");
        expectAnswer(request, "Hi", "MISS");
    }

    @Test
    void changedChannelTargetShouldNotReuseOldReply() {
        expectAnswer(question("Greet me"), "Hello", "MISS");
        config.getChannels().get("primary").setActualModel("new-model");
        upstream = req -> answer("Hi", "stop");
        expectAnswer(question("Greet me"), "Hi", "MISS");
    }

    @Test
    void fallbackMustNotMaskPrimaryRecovery() {
        upstream = req -> req.url().getHost().equals("primary.invalid")
                ? Mono.just(ClientResponse.create(HttpStatus.SERVICE_UNAVAILABLE).build()) : answer("backup", "stop");
        expectAnswer(question("Hello"), "backup", "MISS");
        upstream = req -> answer("primary", "stop");
        expectAnswer(question("Hello"), "primary", "MISS");
    }

    @Test
    void twoUserMessagesMustNotReuseASingleTurn() {
        var request = question("Greet me");
        expectAnswer(request, "Hello", "MISS");
        request.setMessages(List.of(ChatMessage.builder().role("user").content("In French").build(),
                request.getMessages().getFirst()));
        upstream = req -> answer("Bonjour", "stop");
        expectAnswer(request, "Bonjour", "MISS");
    }

    @Test
    void missingEmbeddingRouteShouldNotConsumeQuota() {
        tenant.setRpmLimit(1);
        client.post().uri("/v1/embeddings").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        {"model":"missing","input":"test"}""")
                .exchange().expectStatus().isNotFound();
        expectAnswer(question("Hello"), "Hello", "MISS");
    }
}
