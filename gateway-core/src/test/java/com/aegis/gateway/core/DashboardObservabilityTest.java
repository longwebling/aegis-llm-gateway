package com.aegis.gateway.core;

import com.aegis.gateway.common.constant.GatewayConstants;
import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.core.controller.MetricsAdminController;
import com.aegis.gateway.core.exception.GlobalExceptionHandler;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.observability.event.LlmCallEvent;
import com.aegis.gateway.observability.event.LlmCallEvent.Stage;
import com.aegis.gateway.observability.store.ObservabilityMetricsStore;
import com.aegis.gateway.observability.store.TimeSeriesBuckets;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.test.StepVerifier;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 监控大盘后端能力：时间序列分桶、拦截事件补发、实时 SSE 事件流。
 */
class DashboardObservabilityTest {

    private static LlmCallEvent upstream(String channel, int status, long latencyMs) {
        return new LlmCallEvent("t", 1L, "mock-chat", channel, status, false, latencyMs / 2, latencyMs,
                10, 20, new BigDecimal("0.001"), false, null, Instant.now());
    }

    @Test
    void legacyConstructorInfersStage() {
        assertEquals(Stage.UPSTREAM, upstream("c1", 200, 100).stage());
        LlmCallEvent hit = new LlmCallEvent("t", 1L, "m", "semantic-cache", 200, true, 1, 1,
                0, 0, BigDecimal.ZERO, true, null, Instant.now());
        assertEquals(Stage.CACHE, hit.stage());
        assertNull(hit.errorCode());
    }

    @Test
    void timeSeriesBucketsRollAndAggregate() {
        TimeSeriesBuckets ts = new TimeSeriesBuckets(10, 6); // 60s ring
        long now = 1_000_000L; // aligned to 10s
        for (int i = 0; i < 90; i++) {
            ts.record(upstream("c", 200, 100), now);       // ≤100ms bucket
        }
        for (int i = 0; i < 10; i++) {
            ts.record(upstream("c", 200, 1000), now);      // 800-1200ms bucket
        }
        ts.record(LlmCallEvent.blocked("b", 1L, "m", 429, false, 1, Stage.RATE_LIMIT, "RPM_LIMIT_EXCEEDED", "x"), now);

        Map<String, Object> snap = ts.snapshot(60, 10, now);
        @SuppressWarnings("unchecked") List<Long> req = (List<Long>) snap.get("requests");
        @SuppressWarnings("unchecked") List<Long> blocked = (List<Long>) snap.get("blocked");
        @SuppressWarnings("unchecked") List<Long> p95 = (List<Long>) snap.get("p95LatencyMs");
        assertEquals(6, req.size());
        assertEquals(101L, req.get(5), "latest point holds all requests");
        assertEquals(1L, blocked.get(5));
        assertTrue(p95.get(5) > 800 && p95.get(5) <= 1200, "p95 should fall in the slow bucket: " + p95.get(5));
        assertTrue(ts.percentileOver(60, 0.5, now) <= 100, "p50 should be fast");

        // 70 秒后旧桶被覆盖，窗口内不再可见
        Map<String, Object> later = ts.snapshot(60, 10, now + 70);
        @SuppressWarnings("unchecked") List<Long> laterReq = (List<Long>) later.get("requests");
        assertEquals(0L, laterReq.stream().mapToLong(Long::longValue).sum());
    }

    @Test
    void storeTracksBlockedStagesAndUpstreamChannelsOnly() {
        ObservabilityMetricsStore store = new ObservabilityMetricsStore();
        store.record(upstream("openai", 200, 120));
        store.record(upstream("openai", 502, 300));
        store.record(new LlmCallEvent("c", 1L, "m", "semantic-cache", 200, false, 1, 1,
                0, 0, BigDecimal.ZERO, true, null, Instant.now()));
        store.record(LlmCallEvent.blocked("g", 1L, "m", 400, false, 2, Stage.GUARDRAIL, "PROMPT_INJECTION_DETECTED", "x"));
        store.record(LlmCallEvent.blocked("a", null, "-", 401, false, 0, Stage.AUTH, "INVALID_API_KEY", "x"));

        Map<String, Object> summary = store.getSummary();
        assertEquals(5L, summary.get("totalRequests"));
        assertEquals(2L, summary.get("blockedRequests"));
        @SuppressWarnings("unchecked") Map<String, Long> byStage = (Map<String, Long>) summary.get("blockedByStage");
        assertEquals(1L, byStage.get("GUARDRAIL"));
        assertEquals(1L, byStage.get("AUTH"));
        assertFalse(byStage.containsKey("CACHE"));

        List<Map<String, Object>> channels = store.getChannelStats();
        assertEquals(1, channels.size(), "cache/blocked events must not appear as channels");
        assertEquals(2L, channels.get(0).get("requests"));
        assertEquals(0.5, channels.get(0).get("errorRate"));

        store.reset();
        assertEquals(0L, store.getSummary().get("blockedRequests"));
        assertTrue(store.getChannelStats().isEmpty());
    }

    @Test
    void exceptionHandlerPublishesLocalBlocksButNotUpstreamFailures() {
        AsyncCallEventPublisher publisher = new AsyncCallEventPublisher();
        GlobalExceptionHandler handler = new GlobalExceptionHandler(publisher);

        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/v1/chat/completions"));
        exchange.getAttributes().put(GatewayConstants.TRACE_ID_ATTR, "trace-123");
        exchange.getAttributes().put(GatewayConstants.MODEL_ATTR, "mock-chat");
        exchange.getAttributes().put(GatewayConstants.STREAM_ATTR, true);

        StepVerifier.create(publisher.liveEvents().take(1))
                .then(() -> {
                    // 上游失败已由 Orchestrator 发布，此处不应重复
                    handler.handleGatewayException(new GatewayException(503, "CIRCUIT_BREAKER_OPEN", "open"), exchange).block();
                    handler.handleGatewayException(new GatewayException(400, "PROMPT_INJECTION_DETECTED", "inj"), exchange).block();
                })
                .assertNext(e -> {
                    assertEquals(Stage.GUARDRAIL, e.stage());
                    assertEquals("PROMPT_INJECTION_DETECTED", e.errorCode());
                    assertEquals("trace-123", e.traceId());
                    assertEquals("mock-chat", e.logicalModel());
                    assertEquals(400, e.httpStatus());
                    assertTrue(e.streamMode());
                })
                .expectComplete()
                .verify(Duration.ofSeconds(3));

        // 等待异步 worker 落库后核对：只有一条事件
        await(() -> publisher.getMetricsStore().getRecentEvents(10).size() == 1);
        assertEquals(1, publisher.getMetricsStore().getRecentEvents(10).size());
        publisher.shutdown();
    }

    @Test
    void sseStreamPushesLiveCallEvents() {
        AsyncCallEventPublisher publisher = new AsyncCallEventPublisher();
        MetricsAdminController controller = new MetricsAdminController(publisher, null, null, null);

        StepVerifier.create(controller.eventStream().take(2))
                .assertNext(hello -> assertEquals("hello", hello.event()))
                .then(() -> publisher.publish(upstream("openai", 200, 150)))
                .assertNext(sse -> {
                    assertEquals("call", sse.event());
                    assertInstanceOf(LlmCallEvent.class, sse.data());
                    assertEquals("openai", ((LlmCallEvent) sse.data()).actualChannel());
                })
                .expectComplete()
                .verify(Duration.ofSeconds(3));
        publisher.shutdown();
    }

    private static void await(java.util.function.BooleanSupplier cond) {
        long deadline = System.currentTimeMillis() + 2000;
        while (!cond.getAsBoolean() && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
