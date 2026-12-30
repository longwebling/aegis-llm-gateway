package com.aegis.gateway.core.observability;

import com.aegis.gateway.core.config.DynamicConfigSyncService;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.observability.event.LlmCallEvent;
import com.aegis.gateway.observability.kafka.KafkaCallLogProducer;
import com.aegis.gateway.observability.sink.CallLogBatchWriter;
import com.aegis.gateway.observability.store.ObservabilityMetricsStore;
import com.aegis.gateway.provider.model.ProviderChannelConfig;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * 主链路零阻塞的异步事件发布器：
 * 1. 实时写入内存 ObservabilityMetricsStore + 广播至 directBestEffort SSE 热流（驱动大盘拓扑动画与 P50/P95 分桶）；
 * 2. 开启 Kafka 时投递至 Kafka Topic 异步削峰消费入库；未开启 Kafka 但开启 MySQL 持久化时直接异步批量落盘 llm_call_log。
 */
@Slf4j
@Component
public class AsyncCallEventPublisher {

    private static final BigDecimal ONE_THOUSAND = BigDecimal.valueOf(1000);

    private final ObservabilityMetricsStore metricsStore = new ObservabilityMetricsStore();
    private final GatewayProperties gatewayProperties;
    private final KafkaCallLogProducer kafkaProducer;
    private final CallLogBatchWriter batchWriter;

    private final ExecutorService asyncExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "aegis-observability-worker");
        t.setDaemon(true);
        return t;
    });

    /**
     * 实时事件广播：directBestEffort —— 无订阅者时直接丢弃、慢订阅者丢事件，
     * 绝不积压内存或反压到网关主链路。仅在单线程 worker 内 emit，天然串行，无需额外同步。
     */
    private final Sinks.Many<LlmCallEvent> liveSink = Sinks.many().multicast().directBestEffort();

    public AsyncCallEventPublisher() {
        this.gatewayProperties = null;
        this.kafkaProducer = null;
        this.batchWriter = null;
    }

    @Autowired
    public AsyncCallEventPublisher(GatewayProperties gatewayProperties,
                                   ObjectProvider<KafkaCallLogProducer> kafkaProducerProvider,
                                   ObjectProvider<CallLogBatchWriter> batchWriterProvider,
                                   ObjectProvider<DynamicConfigSyncService> configSyncProvider) {
        this.gatewayProperties = gatewayProperties;
        this.kafkaProducer = kafkaProducerProvider.getIfAvailable();
        this.batchWriter = batchWriterProvider.getIfAvailable();
        DynamicConfigSyncService syncService = configSyncProvider.getIfAvailable();
        if (this.batchWriter != null && syncService != null) {
            this.batchWriter.setChannelIdResolver(syncService::resolveChannelId);
        }
    }

    public void publish(LlmCallEvent event) {
        if (event == null) {
            return;
        }
        try {
            asyncExecutor.execute(() -> record(event));
        } catch (RejectedExecutionException ex) {
            log.warn("Event publisher is shutting down, dropping event traceId={}", event.traceId());
        }
    }

    private void record(LlmCallEvent event) {
        try {
            metricsStore.record(event);
            liveSink.tryEmitNext(event);
            forwardForPersistence(event);
            log.debug("[traceId={}] Recorded async LlmCallEvent | model={} | stage={} | cacheHit={} | ttft={}ms | cost={}",
                    event.traceId(), event.logicalModel(), event.stage(), event.cacheHit(), event.ttftMs(), event.costAmount());
        } catch (Exception ex) {
            log.warn("Failed to record observability event: {}", ex.getMessage());
        }
    }

    private void forwardForPersistence(LlmCallEvent event) {
        if (gatewayProperties == null) {
            return;
        }
        if (gatewayProperties.getObservability().isKafkaEnabled() && kafkaProducer != null) {
            kafkaProducer.send(event);
        } else if (gatewayProperties.getPersistence().isEnabled() && batchWriter != null) {
            batchWriter.enqueue(event);
        }
    }

    /** 实时调用事件流（热流，订阅后仅接收之后发生的事件）。 */
    public Flux<LlmCallEvent> liveEvents() {
        return liveSink.asFlux();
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
        try {
            if (!asyncExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                log.error("Event publisher shutdown timed out, dropping {} queued events", asyncExecutor.shutdownNow().size());
            }
        } catch (InterruptedException ex) {
            log.error("Event publisher shutdown interrupted, dropping {} queued events", asyncExecutor.shutdownNow().size());
            Thread.currentThread().interrupt();
        } finally {
            liveSink.tryEmitComplete();
        }
    }
}
