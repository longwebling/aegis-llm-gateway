package com.aegis.gateway.core.observability;

import com.aegis.gateway.observability.event.LlmCallEvent;
import com.aegis.gateway.observability.store.ObservabilityMetricsStore;
import com.aegis.gateway.provider.model.ProviderChannelConfig;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 主链路零阻塞的异步事件发布器：
 * 通过独立虚拟线程/单线程队列异步记录调用指标与费用，后续可扩展转发至 Kafka Topic 落盘 MySQL。
 */
@Slf4j
@Component
public class AsyncCallEventPublisher {

    private static final BigDecimal ONE_THOUSAND = BigDecimal.valueOf(1000);

    private final ObservabilityMetricsStore metricsStore = new ObservabilityMetricsStore();
    private final ExecutorService asyncExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "aegis-observability-worker");
        t.setDaemon(true);
        return t;
    });

    public void publish(LlmCallEvent event) {
        if (event == null) {
            return;
        }
        asyncExecutor.submit(() -> {
            try {
                metricsStore.record(event);
                log.debug("[traceId={}] Recorded async LlmCallEvent | model={} | cacheHit={} | ttft={}ms | cost={}",
                        event.traceId(), event.logicalModel(), event.cacheHit(), event.ttftMs(), event.costAmount());
            } catch (Exception ex) {
                log.warn("Failed to record observability event: {}", ex.getMessage());
            }
        });
    }

    public ObservabilityMetricsStore getMetricsStore() {
        return metricsStore;
    }

    public static BigDecimal calculateCost(ProviderChannelConfig channel, int promptTokens, int completionTokens) {
        if (channel == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal inPrice = Objects.requireNonNullElse(channel.getInputPricePer1k(), BigDecimal.ZERO);
        BigDecimal outPrice = Objects.requireNonNullElse(channel.getOutputPricePer1k(), BigDecimal.ZERO);

        BigDecimal inCost = inPrice.multiply(BigDecimal.valueOf(Math.max(0, promptTokens)))
                .divide(ONE_THOUSAND, 6, RoundingMode.HALF_UP);
        BigDecimal outCost = outPrice.multiply(BigDecimal.valueOf(Math.max(0, completionTokens)))
                .divide(ONE_THOUSAND, 6, RoundingMode.HALF_UP);
        return inCost.add(outCost);
    }

    @PreDestroy
    public void shutdown() {
        asyncExecutor.shutdown();
    }
}
