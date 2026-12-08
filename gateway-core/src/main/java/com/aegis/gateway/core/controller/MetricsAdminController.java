package com.aegis.gateway.core.controller;

import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.observability.event.LlmCallEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

/**
 * 实时可观测统计查询接口（供管理端大盘与压测后核对指标使用）。
 */
@RestController
@RequestMapping("/admin/metrics")
@RequiredArgsConstructor
public class MetricsAdminController {

    private final AsyncCallEventPublisher eventPublisher;

    @GetMapping("/summary")
    public Mono<Map<String, Object>> summary() {
        return Mono.fromSupplier(() -> eventPublisher.getMetricsStore().getSummary());
    }

    @GetMapping("/recent")
    public Mono<List<LlmCallEvent>> recent(@RequestParam(defaultValue = "20") int limit) {
        return Mono.fromSupplier(() -> eventPublisher.getMetricsStore().getRecentEvents(limit));
    }
}
