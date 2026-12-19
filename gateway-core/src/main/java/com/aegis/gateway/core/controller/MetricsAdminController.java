package com.aegis.gateway.core.controller;

import com.aegis.gateway.core.cache.SemanticCacheService;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.observability.event.LlmCallEvent;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 实时可观测统计、路由配置与熔断状态管理接口（供监控看板与压测核对使用）。
 */
@RestController
@RequestMapping("/admin")
@RequiredArgsConstructor
public class MetricsAdminController {

    private final AsyncCallEventPublisher eventPublisher;
    private final GatewayProperties gatewayProperties;
    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final SemanticCacheService semanticCacheService;

    @GetMapping("/metrics/summary")
    public Mono<Map<String, Object>> summary(@RequestParam(required = false) Integer window) {
        return Mono.fromSupplier(() -> {
            if (window == null) {
                return eventPublisher.getMetricsStore().getSummary();
            }
            int safeWindow = Math.max(60, Math.min(window, 3600));
            return eventPublisher.getMetricsStore().getSummary(safeWindow);
        });
    }

    @GetMapping("/metrics/recent")
    public Mono<List<LlmCallEvent>> recent(@RequestParam(defaultValue = "20") int limit) {
        return Mono.fromSupplier(() -> eventPublisher.getMetricsStore().getRecentEvents(limit));
    }

    @GetMapping("/metrics/timeseries")
    public Mono<Map<String, Object>> timeseries(@RequestParam(defaultValue = "900") int window,
                                                @RequestParam(defaultValue = "10") int step) {
        int safeWindow = Math.max(60, Math.min(window, 3600));
        int safeStep = Math.max(10, Math.min(step, 300));
        return Mono.fromSupplier(() -> eventPublisher.getMetricsStore().getTimeSeries(safeWindow, safeStep));
    }

    @GetMapping("/metrics/channels")
    public Mono<List<Map<String, Object>>> channelStats() {
        return Mono.fromSupplier(() -> eventPublisher.getMetricsStore().getChannelStats());
    }

    /**
     * 实时调用事件 SSE 流：每条 LlmCallEvent 推送为 {@code event: call}，并每 15s 发送心跳防止代理断连。
     */
    @GetMapping(value = "/events/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<Object>> eventStream() {
        Flux<ServerSentEvent<Object>> events = eventPublisher.liveEvents()
                .map(e -> ServerSentEvent.<Object>builder(e).event("call").id(e.traceId()).build());
        Flux<ServerSentEvent<Object>> heartbeat = Flux.interval(Duration.ofSeconds(15))
                .map(i -> ServerSentEvent.<Object>builder("ping").event("heartbeat").build());
        Flux<ServerSentEvent<Object>> hello = Flux.just(
                ServerSentEvent.<Object>builder("connected").event("hello").retry(Duration.ofSeconds(3)).build());
        return Flux.concat(hello, Flux.merge(events, heartbeat));
    }

    @PostMapping("/metrics/reset")
    public Mono<Map<String, String>> resetMetrics() {
        return Mono.fromSupplier(() -> {
            eventPublisher.getMetricsStore().reset();
            return Map.of("status", "ok", "message", "Metrics reset");
        });
    }

    @PostMapping("/cache/clear")
    public Mono<Map<String, String>> clearCache() {
        return Mono.fromSupplier(() -> {
            semanticCacheService.clear();
            return Map.of("status", "ok", "message", "Semantic cache cleared");
        });
    }

    @GetMapping("/config/overview")
    public Mono<Map<String, Object>> configOverview() {
        return Mono.fromSupplier(() -> {
            List<Map<String, Object>> routes = new ArrayList<>();
            gatewayProperties.getRoutes().forEach((logicalModel, rule) -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("logicalModel", logicalModel);
                item.put("strategy", rule.getStrategy());
                item.put("primaryChannels", rule.getPrimaryChannels());
                item.put("fallbackChannels", rule.getFallbackChannels());
                item.put("enableCache", rule.isEnableCache());
                item.put("timeoutMs", rule.getTimeoutMs());
                routes.add(item);
            });

            List<Map<String, Object>> channels = new ArrayList<>();
            gatewayProperties.getChannels().forEach((name, cfg) -> {
                String cbName = "channel-" + (cfg.getChannelName() != null ? cfg.getChannelName() : name);
                CircuitBreaker cb = circuitBreakerRegistry.circuitBreaker(cbName);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("channelName", name);
                item.put("providerType", cfg.getProviderType());
                item.put("actualModel", cfg.getActualModel());
                item.put("weight", cfg.getWeight());
                item.put("inputPricePer1k", cfg.getInputPricePer1k());
                item.put("outputPricePer1k", cfg.getOutputPricePer1k());
                item.put("circuitBreakerState", cb.getState().name());
                item.put("failureRate", cb.getMetrics().getFailureRate());
                item.put("slowCallRate", cb.getMetrics().getSlowCallRate());
                item.put("bufferedCalls", cb.getMetrics().getNumberOfBufferedCalls());
                item.put("failedCalls", cb.getMetrics().getNumberOfFailedCalls());
                item.put("notPermittedCalls", cb.getMetrics().getNumberOfNotPermittedCalls());
                channels.add(item);
            });

            Map<String, Object> overview = new LinkedHashMap<>();
            overview.put("authEnabled", gatewayProperties.isAuthEnabled());
            overview.put("rateLimitMode", gatewayProperties.getRateLimit().getMode());
            overview.put("semanticCacheEnabled", gatewayProperties.getSemanticCache().isEnabled());
            overview.put("guardrailEnabled", gatewayProperties.getGuardrail().isEnabled());
            overview.put("routes", routes);
            overview.put("channels", channels);
            return overview;
        });
    }
}
