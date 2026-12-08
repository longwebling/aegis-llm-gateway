package com.aegis.gateway.core.controller;

import com.aegis.gateway.core.cache.SemanticCacheService;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.observability.event.LlmCallEvent;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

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
    public Mono<Map<String, Object>> summary() {
        return Mono.fromSupplier(() -> eventPublisher.getMetricsStore().getSummary());
    }

    @GetMapping("/metrics/recent")
    public Mono<List<LlmCallEvent>> recent(@RequestParam(defaultValue = "20") int limit) {
        return Mono.fromSupplier(() -> eventPublisher.getMetricsStore().getRecentEvents(limit));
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
