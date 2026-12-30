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
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.util.retry.Retry;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * 异步批量日志落盘器（MySQL R2DBC llm_call_log）：
 * - 满批（默认 20 条）或每 2 秒触发一次异步写入，投递线程无需等待数据库；
 * - 一次只写一批，写入期间的记录仍计入队列容量。停机时停止接收并限时等待排空。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "aegis.gateway.persistence.enabled", havingValue = "true", matchIfMissing = true)
public class CallLogBatchWriter {

    private static final int DEFAULT_BATCH_SIZE = 20;
    private static final int MAX_BATCH_SIZE = 50;
    private static final int MAX_QUEUE_SIZE = 10_000;
    private static final int MAX_RETRIES = 2;
    private static final int SHUTDOWN_SECONDS = 10;
    private static final ZoneId CHINA_ZONE = ZoneId.of("Asia/Shanghai");

    private final LlmCallLogRepository repository;
    private final ArrayDeque<LlmCallEvent> queue = new ArrayDeque<>();
    private final CountDownLatch drained = new CountDownLatch(1);
    private final Sinks.Empty<Void> abort = Sinks.empty();
    private boolean flushing;
    private boolean closing;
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
        synchronized (this) {
            if (closing || queue.size() >= MAX_QUEUE_SIZE) {
                log.warn("Call log queue {}, dropping event traceId={}", closing ? "closed" : "full", event.traceId());
                return;
            }
            queue.addLast(event);
            if (flushing || queue.size() < DEFAULT_BATCH_SIZE) {
                return;
            }
        }
        flushBatch();
    }

    public void flushBatch() {
        synchronized (this) {
            if (flushing || queue.isEmpty()) {
                return;
            }
            flushing = true;
        }
        Mono.defer(this::writeBatch)
                .repeat(this::continueFlushing)
                .takeUntilOther(abort.asMono())
                .subscribe();
    }

    private Mono<Void> writeBatch() {
        List<LlmCallEvent> batch;
        synchronized (this) {
            batch = queue.stream().limit(MAX_BATCH_SIZE).toList();
        }
        // R2DBC 可能在事务回滚前已回填部分自增 ID。每次重试从原事件生成全新的实体。
        return Mono.defer(() -> repository.saveAll(batch.stream().map(this::toEntity).toList()).then())
                .timeout(Duration.ofSeconds(5))
                .retryWhen(Retry.backoff(MAX_RETRIES, Duration.ofMillis(100))
                        .onRetryExhaustedThrow((spec, signal) -> signal.failure()))
                .onErrorResume(ex -> {
                    log.error("Dropping {} call logs after {} write attempts, first traceId={}: {}",
                            batch.size(), MAX_RETRIES + 1, batch.getFirst().traceId(), ex.getMessage());
                    return Mono.empty();
                })
                .doOnSuccess(ignored -> {
                    synchronized (this) {
                        for (int i = 0; i < batch.size(); i++) {
                            queue.removeFirst();
                        }
                    }
                });
    }

    private synchronized boolean continueFlushing() {
        if (queue.size() >= DEFAULT_BATCH_SIZE || (closing && !queue.isEmpty())) {
            return true;
        }
        flushing = false;
        if (closing) {
            drained.countDown();
        }
        return false;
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
                .actualChannelName(event.actualChannel())
                .eventStage(event.stage().name())
                .errorCode(event.errorCode())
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
        scheduler.shutdown();
        synchronized (this) {
            closing = true;
            if (queue.isEmpty()) {
                return;
            }
        }
        flushBatch();
        try {
            if (drained.await(SHUTDOWN_SECONDS, TimeUnit.SECONDS)) {
                return;
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        abort.tryEmitEmpty();
        synchronized (this) {
            log.error("Stopped waiting for call log persistence with {} unconfirmed rows", queue.size());
        }
    }
}
