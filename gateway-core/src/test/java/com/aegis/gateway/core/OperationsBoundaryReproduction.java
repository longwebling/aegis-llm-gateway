package com.aegis.gateway.core;

import com.aegis.gateway.admin.controller.AdminManagementController;
import com.aegis.gateway.admin.service.ConfigChangeNotifier;
import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.core.observability.ObservabilityHydrationService;
import com.aegis.gateway.observability.event.LlmCallEvent;
import com.aegis.gateway.observability.repository.LlmCallLogRepository;
import com.aegis.gateway.observability.sink.CallLogBatchWriter;
import com.aegis.gateway.observability.store.TimeSeriesBuckets;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OperationsBoundaryReproduction {
    @Test
    void failedManualRefreshShouldNotReportSuccess() {
        var beans = new StaticListableBeanFactory();
        var failure = new IllegalStateException("offline");
        beans.addBean("sync", (ConfigChangeNotifier) () -> Mono.error(failure));
        // manualReload 只依赖通知器，模拟数据库刷新失败。
        var admin = new AdminManagementController(null, null, null, null, null,
                beans.getBeanProvider(ConfigChangeNotifier.class), new ObjectMapper());
        StepVerifier.create(admin.manualReload())
                .expectErrorMatches(ex -> ex == failure || (ex instanceof GatewayException ge && ge.getHttpStatus() >= 500))
                .verify();
    }

    @Test
    void replayShouldNotTurnAnUpstream400IntoALocalGuardrailBlock() {
        // 仅在 YAML 配置的通道没有 MySQL channelId。
        var original = new LlmCallEvent("trace", 1L, "model", "yaml-channel", 400, false,
                -1, 100, 0, 0, BigDecimal.ZERO, false, "Upstream [yaml-channel] returned 400: invalid parameter",
                Instant.now());
        var repo = new StaticListableBeanFactory().getBeanProvider(LlmCallLogRepository.class);
        var writer = new CallLogBatchWriter(repo);
        var publisher = new AsyncCallEventPublisher();
        try {
            var hydration = new ObservabilityHydrationService(new GatewayProperties(), publisher, repo);
            var restored = hydration.toEvent(writer.toEntity(original), id -> null);
            assertEquals(LlmCallEvent.Stage.UPSTREAM, restored.stage(), restored.toString());
        } finally {
            writer.shutdown();
            publisher.shutdown();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {60, 300})
    void timeSeriesShouldExcludeRequestsOlderThanTheWindowEvenForLargeSteps(int step) {
        var buckets = new TimeSeriesBuckets();
        var event = LlmCallEvent.blocked("trace", 1L, "m", 429, false, 0,
                LlmCallEvent.Stage.RATE_LIMIT, "TPM_LIMIT_EXCEEDED", "Rate limit exceeded");
        buckets.record(event, 480);
        buckets.record(event, 590);
        assertEquals(1L, buckets.summaryOver(60, 600).get("totalRequests"));
        assertEquals(List.of(1L), buckets.snapshot(60, step, 600).get("requests"));
    }
}
