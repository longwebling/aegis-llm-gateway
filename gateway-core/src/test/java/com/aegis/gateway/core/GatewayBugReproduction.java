package com.aegis.gateway.core;

import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatCompletionResponse;
import com.aegis.gateway.common.dto.ChatMessage;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.guardrail.GuardrailService;
import com.aegis.gateway.core.guardrail.StreamingPiiRedactor;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.core.ratelimit.DualRateLimiter;
import com.aegis.gateway.core.ratelimit.TokenEstimator;
import com.aegis.gateway.core.router.DynamicRouter;
import com.aegis.gateway.core.router.ResilientLlmOrchestrator;
import com.aegis.gateway.observability.event.LlmCallEvent;
import com.aegis.gateway.provider.adapter.LlmProviderAdapter;
import com.aegis.gateway.provider.adapter.OpenAiCompatibleAdapter;
import com.aegis.gateway.provider.adapter.ProviderRegistry;
import com.aegis.gateway.provider.model.ProviderChannelConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;

/**
 * docs/BUG_REVIEW.md 的非缓存回归用例。在项目根目录显式运行：
 * mvn -pl gateway-core -am test -Dtest=GatewayBugReproduction -Dsurefire.failIfNoSpecifiedTests=false
 */
@Timeout(15)
class GatewayBugReproduction {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TokenEstimator ESTIMATOR = new TokenEstimator();
    private static final ServerSentEvent<String> DONE = ServerSentEvent.builder("[DONE]").build();
    private static final ServerSentEvent<String> TEXT = frame("\"content\":\"abc\"", "null");
    private static final ServerSentEvent<String> STOP = frame("", "\"stop\"");
    private final GatewayProperties config = new GatewayProperties();
    private final List<String> completed = new ArrayList<>();
    private final List<Integer> statuses = new ArrayList<>();
    private final AsyncCallEventPublisher audit = new AsyncCallEventPublisher() {
        @Override
        public void publish(LlmCallEvent event) {
            statuses.add(event.httpStatus());
        }
    };

    @AfterEach
    void shutdown() {
        audit.shutdown();
    }

    @Test
    void r1_tpmReconciliationMustPreserveRpmRefill() throws InterruptedException {
        config.getRateLimit().setMode("memory");
        var limiter = new DualRateLimiter(config, new StaticListableBeanFactory()
                .getBeanProvider(ReactiveStringRedisTemplate.class));
        var control = drain(limiter, 1L);
        var experiment = drain(limiter, 2L);
        // 60 RPM 每秒恢复一个额度。校准后立即申请，避免在两行之间暂停调试。
        Thread.sleep(1200);
        limiter.reconcileTpm(experiment, 10, 5).block();
        var actual = limiter.tryAcquire(experiment, 10).block();
        var baseline = limiter.tryAcquire(control, 10).block();
        assertTrue(baseline.allowed(), "未校准的对照组应已恢复额度：" + baseline);
        assertTrue(actual.allowed(), "R1 同样等待 1.2 秒，仅实验组校准了 TPM：" + actual);
    }

    private GatewayProperties.TenantConfig drain(DualRateLimiter limiter, long id) {
        var tenant = new GatewayProperties.TenantConfig();
        tenant.setTenantId(id);
        tenant.setRpmLimit(60);
        tenant.setTpmLimit(100_000L);
        for (int i = 0; i < 60; i++) {
            assertTrue(limiter.tryAcquire(tenant, 10).block().allowed());
        }
        return tenant;
    }

    @Test
    void p1_upstreamJsonMustOmitInternalStreamEnabled() throws Exception {
        var upstream = new OpenAiCompatibleAdapter(WebClient.builder())
                .buildUpstreamChatRequest(request(), "real-model", true);
        var body = JSON.readTree(JSON.writeValueAsBytes(upstream));
        assertTrue(body.path("stream").asBoolean());
        assertTrue(body.at("/stream_options/include_usage").asBoolean());
        assertFalse(body.has("streamEnabled"), "P1 实际序列化请求：" + body);
    }

    @Test
    void s0_timeoutBeforeAnyFrameUsesBackup() {
        assertBackup(Flux.error(new TimeoutException()));
    }

    @Test
    void s2_roleOnlyBeforeTimeoutShouldStillUseBackup() {
        var role = frame("\"role\":\"assistant\"", "null");
        assertBackup(Flux.just(role).concatWith(Flux.error(new TimeoutException())));
    }

    @Test
    void s2_successKeepsRoleAndAcceptsFinishReasonWithoutDone() {
        var role = frame("\"role\":\"assistant\",\"content\":\"\"", "null");
        var result = stream(Flux.just(role, TEXT, STOP)).collectList().block();
        assertEquals(List.of(role, TEXT, STOP), result);
        assertEquals(List.of("abc"), completed);
        assertEquals(List.of(200), statuses);
    }

    @Test
    void s2_toolCallBeforeTimeoutMustNotRetry() {
        var tool = frame("\"tool_calls\":[{\"index\":0,\"id\":\"call_1\"}]", "null");
        var result = stream(Flux.just(tool).concatWith(Flux.error(new TimeoutException()))).collectList().block();
        assertEquals(tool, result.getFirst());
        assertEquals("error", result.getLast().event());
        assertEquals(List.of(502), statuses);
        assertTrue(completed.isEmpty());
    }

    private void assertBackup(Flux<ServerSentEvent<String>> primary) {
        var result = stream(primary).collectList().block();
        assertEquals(List.of("backup"), completed, "预期备用通道完成回答，实际事件：" + result);
        assertFalse(result.stream().anyMatch(e -> e.data().contains("assistant")), "备用响应不能混入主通道角色帧");
        assertTrue(result.stream().anyMatch(e -> e.data().contains("backup")));
    }

    @Test
    void control_separateStopAndDoneFlushShortReply() throws Exception {
        var visible = redact(stream(Flux.just(TEXT, STOP, DONE)));
        assertEquals(List.of("abc"), completed);
        assertEquals(List.of(200), statuses);
        assertCompleteReply(visible);
    }

    @Test
    void s1_textAndStopInSameFrameMustPreserveFinishReason() throws Exception {
        var last = frame("\"content\":\"abc\"", "\"stop\"");
        assertCompleteReply(redact(Flux.just(last, DONE)));
    }

    @Test
    void s1_finalFrameMustRedactAcrossChunksAndPreserveLength() throws Exception {
        var start = frame("\"content\":\"138\"", "null");
        var last = frame("\"content\":\"12345678\"", "\"length\"");
        var visible = redact(Flux.just(start, last, DONE));
        assertEquals(2, visible.size());
        var choice = JSON.readTree(visible.getFirst()).at("/choices/0");
        String expected = new GuardrailService().redactPii("13812345678");
        assertNotEquals("13812345678", expected);
        assertEquals(expected, choice.at("/delta/content").asText());
        assertEquals("length", choice.path("finish_reason").asText());
        assertEquals("[DONE]", visible.getLast());
    }

    private void assertCompleteReply(List<String> visible) throws Exception {
        assertEquals("[DONE]", visible.getLast());
        var reasons = new ArrayList<String>();
        var text = new StringBuilder();
        for (String data : visible.subList(0, visible.size() - 1)) {
            var choice = JSON.readTree(data).at("/choices/0");
            text.append(choice.at("/delta/content").asText(""));
            var reason = choice.path("finish_reason");
            if (reason.isTextual()) reasons.add(reason.asText());
        }
        assertEquals("abc", text.toString());
        assertEquals(List.of("stop"), reasons, "S1 实际输出帧：" + visible);
    }

    @Test
    void s3_eofWithoutTerminalFrameMustNotReportSuccess() {
        // Flux 正常结束，但缺失 finish_reason 和 [DONE]。
        var visible = redact(stream(Flux.just(TEXT)));
        String observed = "S3 客户端帧=" + visible + "，完成回调=" + completed + "，审计状态=" + statuses;
        assertAll(observed,
                () -> assertTrue(completed.isEmpty(), "不应触发回答完成回调"),
                () -> assertEquals(List.of(502), statuses, "应记录失败审计"),
                () -> assertTrue(visible.stream().anyMatch(s -> s.contains("MID_STREAM_ERROR"))));
    }

    private List<String> redact(Flux<ServerSentEvent<String>> events) {
        return new StreamingPiiRedactor(new GuardrailService(), JSON)
                .apply(events).map(ServerSentEvent::data).collectList().block();
    }

    private static ChatCompletionRequest request() {
        return ChatCompletionRequest.builder().model("m").stream(true)
                .messages(List.of(ChatMessage.builder().role("user").content("Hello").build())).build();
    }

    private static ServerSentEvent<String> frame(String fields, String reason) {
        return ServerSentEvent.builder("""
                {"choices":[{"index":0,"delta":{%s},"finish_reason":%s}]}""".formatted(fields, reason)).build();
    }

    private Flux<ServerSentEvent<String>> stream(Flux<ServerSentEvent<String>> primary) {
        var first = ProviderChannelConfig.builder().channelName("primary").providerType("mock").build();
        var second = ProviderChannelConfig.builder().channelName("backup").providerType("mock").build();
        var router = new DynamicRouter(config) {
            @Override
            public List<ProviderChannelConfig> resolveCandidateChannels(String model) {
                return List.of(first, second);
            }
        };
        var adapter = new LlmProviderAdapter() {
            @Override
            public boolean supports(String type) {
                return "mock".equals(type);
            }

            @Override
            public Mono<ChatCompletionResponse> chatCompletion(ProviderChannelConfig channel,
                                                                ChatCompletionRequest request) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Flux<ServerSentEvent<String>> chatCompletionStream(ProviderChannelConfig channel,
                                                                      ChatCompletionRequest request) {
                return channel == first ? primary : Flux.just(frame("\"content\":\"backup\"", "null"), STOP, DONE);
            }
        };
        var service = new ResilientLlmOrchestrator(router, new ProviderRegistry(List.of(adapter)),
                CircuitBreakerRegistry.ofDefaults(), JSON, audit, ESTIMATOR);
        return service.executeChatStream("review", 1L, request(), n -> {}, completed::add);
    }
}
