package com.aegis.gateway.core;

import com.aegis.gateway.core.config.DynamicConfigSyncService;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.observability.entity.LlmCallLogEntity;
import com.aegis.gateway.observability.event.LlmCallEvent;
import com.aegis.gateway.observability.kafka.KafkaCallLogProducer;
import com.aegis.gateway.observability.repository.LlmCallLogRepository;
import com.aegis.gateway.observability.sink.CallLogBatchWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.Mockito.*;

@Timeout(10)
class CallLogDeliveryTest {

    private static LlmCallEvent event(int id) {
        return LlmCallEvent.blocked("trace-" + id, 1L, "model", 429, false, 2,
                LlmCallEvent.Stage.RATE_LIMIT, "TPM_LIMIT_EXCEEDED", "Rate limit exceeded");
    }

    @Test
    void failedTransactionRetriesAllRowsWithFreshIdsBeforeShutdownReturns() {
        var repo = mock(LlmCallLogRepository.class);
        var attempts = new AtomicInteger();
        List<String> saved = new ArrayList<>();
        when(repo.saveAll(anyIterable())).thenAnswer(invocation -> {
            List<LlmCallLogEntity> rows = invocation.getArgument(0);
            if (attempts.incrementAndGet() == 1) {
                // An insert may populate the generated ID before the batch transaction rolls back.
                rows.getFirst().setId(1L);
                return Flux.just(rows.getFirst()).concatWith(Flux.error(new IllegalStateException("rollback")));
            }
            return Flux.fromIterable(rows).doOnNext(row -> {
                assertNull(row.getId());
                saved.add(row.getTraceId());
            });
        });
        var writer = new CallLogBatchWriter(repo);
        writer.enqueue(event(1));
        writer.enqueue(event(2));
        writer.shutdown();
        assertEquals(2, attempts.get());
        assertEquals(List.of("trace-1", "trace-2"), saved);
    }

    @Test
    void permanentFailureHasABoundedNumberOfAttempts() {
        var repo = mock(LlmCallLogRepository.class);
        when(repo.saveAll(anyIterable())).thenReturn(Flux.error(new IllegalStateException("offline")));
        var writer = new CallLogBatchWriter(repo);
        writer.enqueue(event(1));
        writer.shutdown();
        verify(repo, times(3)).saveAll(anyIterable());
    }

    @Test
    void shutdownWaitsForTheActiveWriteAndDrainsTheRemainingQueueInOrder() throws Exception {
        var repo = mock(LlmCallLogRepository.class);
        var release = Sinks.<Void>empty();
        var started = new CountDownLatch(1);
        List<String> saved = new ArrayList<>();
        when(repo.saveAll(anyIterable())).thenAnswer(invocation -> {
            Iterable<LlmCallLogEntity> rows = invocation.getArgument(0);
            return release.asMono().doOnSubscribe(s -> started.countDown())
                    .thenMany(Flux.fromIterable(rows)).doOnNext(row -> saved.add(row.getTraceId()));
        });
        var writer = new CallLogBatchWriter(repo);
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 123; i++) {
            writer.enqueue(event(i));
            expected.add("trace-" + i);
        }
        assertTrue(started.await(2, TimeUnit.SECONDS));
        var shutdown = CompletableFuture.runAsync(writer::shutdown);
        try {
            assertThrows(TimeoutException.class, () -> shutdown.get(100, TimeUnit.MILLISECONDS));
        } finally {
            release.tryEmitEmpty();
        }
        shutdown.get(2, TimeUnit.SECONDS);
        assertEquals(expected, saved);
    }

    @Test
    void publisherFinishesAcceptedEventsBeforeTheWriterIsDestroyed() throws Exception {
        var beans = new StaticListableBeanFactory();
        var writer = mock(CallLogBatchWriter.class);
        beans.addBean("writer", writer);
        var publisher = new AsyncCallEventPublisher(new GatewayProperties(),
                beans.getBeanProvider(KafkaCallLogProducer.class), beans.getBeanProvider(CallLogBatchWriter.class),
                beans.getBeanProvider(DynamicConfigSyncService.class));
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        publisher.liveEvents().take(1).subscribe(e -> {
            started.countDown();
            try {
                release.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        var first = event(1);
        var second = event(2);
        publisher.publish(first);
        publisher.publish(second);
        assertTrue(started.await(2, TimeUnit.SECONDS));
        var shutdown = CompletableFuture.runAsync(publisher::shutdown);
        try {
            assertThrows(TimeoutException.class, () -> shutdown.get(100, TimeUnit.MILLISECONDS));
        } finally {
            release.countDown();
        }
        shutdown.get(2, TimeUnit.SECONDS);
        verify(writer).enqueue(first);
        verify(writer).enqueue(second);
    }
}
