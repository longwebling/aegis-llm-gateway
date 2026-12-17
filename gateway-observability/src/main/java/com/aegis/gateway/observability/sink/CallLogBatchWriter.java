package com.aegis.gateway.observability.sink;

import com.aegis.gateway.observability.entity.LlmCallLogEntity;
import com.aegis.gateway.observability.event.LlmCallEvent;
import com.aegis.gateway.observability.repository.LlmCallLogRepository;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * 异步批量日志落盘器（MySQL R2DBC llm_call_log）：
 * - 网关主链路与 Kafka 消费者均可无阻塞投递事件至无锁队列；
 * - 满批（默认 20 条）或每 2 秒定时批量 saveAll 写入 MySQL，大幅降低数据库 IOPS；
 * - 停机时 @PreDestroy 优雅刷盘，避免日志丢失。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "aegis.gateway.persistence.enabled", havingValue = "true", matchIfMissing = true)
public class CallLogBatchWriter {

    private static final int DEFAULT_BATCH_SIZE = 20;
    private static final int MAX_QUEUE_SIZE = 10_000;
    private static final ZoneId CHINA_ZONE = ZoneId.of("Asia/Shanghai");

    private final LlmCallLogRepository repository;
    private final ConcurrentLinkedQueue<LlmCallEvent> queue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger queuedCount = new AtomicInteger(0);
    private volatile Function<String, Long> channelIdResolver = name -> null;

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "aegis-calllog-batch-flusher");
        t.setDaemon(true);
        return t;
    });

    @Autowired
    public CallLogBatchWriter(ObjectProvider<LlmCallLogRepository> repositoryProvider) {
        this.repository = repositoryProvider.getIfAvailable();
        this.scheduler.scheduleWithFixedDelay(this::flushBatch, 2, 2, TimeUnit.SECONDS);
    }

    public CallLogBatchWriter(LlmCallLogRepository repository) {
        this.repository = repository;
    }

    public void setChannelIdResolver(Function<String, Long> resolver) {
        if (resolver != null) {
            this.channelIdResolver = resolver;
        }
    }

    public void enqueue(LlmCallEvent event) {
        if (event == null || repository == null) {
            return;
        }
        if (queuedCount.get() >= MAX_QUEUE_SIZE) {
            log.warn("CallLogBatchWriter queue full ({}), dropping event traceId={}", MAX_QUEUE_SIZE, event.traceId());
            return;
        }
        queue.offer(event);
        if (queuedCount.incrementAndGet() >= DEFAULT_BATCH_SIZE) {
            flushBatch();
        }
    }

    public void flushBatch() {
        if (repository == null || queue.isEmpty()) {
            return;
        }
        List<LlmCallLogEntity> batch = new ArrayList<>(DEFAULT_BATCH_SIZE);
        for (int i = 0; i < 50; i++) {
            LlmCallEvent event = queue.poll();
            if (event == null) {
                break;
            }
            queuedCount.decrementAndGet();
            batch.add(toEntity(event));
        }
        if (batch.isEmpty()) {
            return;
        }
        repository.saveAll(batch)
                .collectList()
                .subscribe(
                        saved -> log.debug("Persisted {} call log rows to MySQL llm_call_log", saved.size()),
                        ex -> log.warn("Failed to persist {} call log rows to MySQL: {}", batch.size(), ex.getMessage())
                );
    }

    public LlmCallLogEntity toEntity(LlmCallEvent event) {
        int prompt = Math.max(0, event.promptTokens());
        int completion = Math.max(0, event.completionTokens());
        String err = event.errorMsg();
        if (err != null && err.length() > 500) {
            err = err.substring(0, 500);
        }
        Instant ts = event.timestamp() != null ? event.timestamp() : Instant.now();

        return LlmCallLogEntity.builder()
                .traceId(event.traceId() != null ? event.traceId() : "unknown")
                .tenantId(event.tenantId() != null ? event.tenantId() : 0L)
                .logicalModel(event.logicalModel() != null ? event.logicalModel() : "unknown")
                .actualChannelId(channelIdResolver.apply(event.actualChannel()))
                .httpStatus(event.httpStatus())
                .streamMode(event.streamMode() ? 1 : 0)
                .ttftMs(event.ttftMs() >= 0 ? (int) Math.min(Integer.MAX_VALUE, event.ttftMs()) : null)
                .totalLatencyMs((int) Math.max(0L, Math.min(Integer.MAX_VALUE, event.totalLatencyMs())))
                .promptTokens(prompt)
                .completionTokens(completion)
                .totalTokens(prompt + completion)
                .costAmount(event.costAmount() != null ? event.costAmount() : BigDecimal.ZERO)
                .cacheHit(event.cacheHit() ? 1 : 0)
                .errorMsg(err)
                .createdAt(LocalDateTime.ofInstant(ts, CHINA_ZONE))
                .build();
    }

    @PreDestroy
    public void shutdown() {
        flushBatch();
        scheduler.shutdown();
    }
}
