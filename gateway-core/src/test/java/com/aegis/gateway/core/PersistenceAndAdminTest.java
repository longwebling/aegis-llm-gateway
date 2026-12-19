package com.aegis.gateway.core;

import com.aegis.gateway.admin.controller.AdminManagementController;
import com.aegis.gateway.admin.entity.ApiKeyEntity;
import com.aegis.gateway.admin.entity.ModelChannelEntity;
import com.aegis.gateway.admin.entity.RouteRuleEntity;
import com.aegis.gateway.admin.entity.TenantEntity;
import com.aegis.gateway.admin.repository.ApiKeyRepository;
import com.aegis.gateway.admin.repository.ModelChannelRepository;
import com.aegis.gateway.admin.repository.RouteRuleRepository;
import com.aegis.gateway.admin.repository.TenantRepository;
import com.aegis.gateway.admin.service.ConfigChangeNotifier;
import com.aegis.gateway.core.config.DynamicConfigSyncService;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.core.observability.ObservabilityHydrationService;
import com.aegis.gateway.observability.entity.LlmCallLogEntity;
import com.aegis.gateway.observability.event.LlmCallEvent;
import com.aegis.gateway.observability.kafka.KafkaCallLogConsumer;
import com.aegis.gateway.observability.repository.LlmCallLogRepository;
import com.aegis.gateway.observability.sink.CallLogBatchWriter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.Mockito.*;

class PersistenceAndAdminTest {

    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    @SuppressWarnings("unchecked")
    void dynamicConfigSyncMergesMysqlSnapshotAndFiltersExpiredKeys() {
        GatewayProperties props = new GatewayProperties();
        DynamicConfigSyncService syncService = new DynamicConfigSyncService(
                props,
                mock(ObjectProvider.class),
                mock(ObjectProvider.class),
                mock(ObjectProvider.class),
                mock(ObjectProvider.class),
                mock(ObjectProvider.class),
                objectMapper
        );

        TenantEntity tenant = TenantEntity.builder()
                .id(10L).name("enterprise-a").status(1).rpmLimit(300).tpmLimit(500_000L).build();
        String validHash = AdminManagementController.sha256Hex("sk-aegis-live-999");
        ApiKeyEntity validKey = ApiKeyEntity.builder()
                .id(1L).tenantId(10L).keyHash(validHash).keyPrefix("sk-aegis-live")
                .allowedModels("[\"pro-route\"]").status(1).expireAt(LocalDateTime.now().plusDays(7)).build();
        ApiKeyEntity expiredKey = ApiKeyEntity.builder()
                .id(2L).tenantId(10L).keyHash("expired-hash").keyPrefix("sk-aegis-old")
                .allowedModels("[\"*\"]").status(1).expireAt(LocalDateTime.now().minusMinutes(5)).build();

        ModelChannelEntity ch1 = ModelChannelEntity.builder()
                .id(101L).channelName("db-deepseek-pro").providerType("deepseek")
                .baseUrl("https://api.deepseek.com/v1").encryptedApiKey("sk-real")
                .actualModel("deepseek-v4-pro").weight(100)
                .inputPricePer1k(new BigDecimal("0.00066")).outputPricePer1k(new BigDecimal("0.00198"))
                .timeoutMs(30000).status(1).build();
        ModelChannelEntity ch2 = ModelChannelEntity.builder()
                .id(102L).channelName("db-deepseek-flash").providerType("deepseek")
                .baseUrl("https://api.deepseek.com/v1").encryptedApiKey("sk-real")
                .actualModel("deepseek-flash").weight(50)
                .inputPricePer1k(new BigDecimal("0.00015")).outputPricePer1k(new BigDecimal("0.00060"))
                .timeoutMs(20000).status(1).build();

        RouteRuleEntity rule = RouteRuleEntity.builder()
                .id(1L).logicalModel("pro-route").strategy("LATENCY")
                .primaryChannelIds("[101]").fallbackChannelIds("[102]")
                .timeoutMs(25000).enableCache(1).status(1).build();

        syncService.applyDatabaseSnapshot(List.of(tenant), List.of(validKey, expiredKey), List.of(ch1, ch2), List.of(rule));

        assertEquals(101L, syncService.resolveChannelId("db-deepseek-pro"));
        assertEquals(102L, syncService.resolveChannelId("db-deepseek-flash"));
        assertTrue(props.getChannels().containsKey("db-deepseek-pro"));
        assertEquals("LATENCY", props.getRoutes().get("pro-route").getStrategy());
        assertEquals(List.of("db-deepseek-pro"), props.getRoutes().get("pro-route").getPrimaryChannels());
        assertEquals(List.of("db-deepseek-flash"), props.getRoutes().get("pro-route").getFallbackChannels());

        // 有效 Key 同步成功，过期 Key 被过滤
        assertEquals(1, props.getTenants().size());
        assertEquals(validHash, props.getTenants().get(0).getApiKey());
        assertEquals(List.of("pro-route"), props.getTenants().get(0).getAllowedModels());
    }

    @Test
    @SuppressWarnings("unchecked")
    void callLogBatchWriterMapsAndPersistsBatchToMysqlRepository() {
        LlmCallLogRepository repo = mock(LlmCallLogRepository.class);
        when(repo.saveAll(anyIterable())).thenAnswer(inv -> {
            Iterable<LlmCallLogEntity> it = inv.getArgument(0);
            return Flux.fromIterable(it);
        });

        CallLogBatchWriter writer = new CallLogBatchWriter(repo);
        writer.setChannelIdResolver(name -> "db-deepseek-pro".equals(name) ? 101L : null);

        LlmCallEvent ev = new LlmCallEvent(
                "trace-db-1", 10L, "pro-route", "db-deepseek-pro",
                200, true, 180, 1200, 100, 250,
                new BigDecimal("0.000600"), false, null, Instant.now()
        );
        writer.enqueue(ev);
        writer.flushBatch();

        ArgumentCaptor<Iterable<LlmCallLogEntity>> captor = ArgumentCaptor.forClass(Iterable.class);
        verify(repo, times(1)).saveAll(captor.capture());

        List<LlmCallLogEntity> saved = (List<LlmCallLogEntity>) captor.getValue();
        assertEquals(1, saved.size());
        LlmCallLogEntity row = saved.get(0);
        assertEquals("trace-db-1", row.getTraceId());
        assertEquals(101L, row.getActualChannelId());
        assertEquals(350, row.getTotalTokens());
        assertEquals(1, row.getStreamMode());
        assertEquals(0, row.getCacheHit());
    }

    @Test
    @SuppressWarnings("unchecked")
    void adminIssueAndRevokeApiKeyStoresOnlySha256HashAndTriggersHotReload() {
        ApiKeyRepository keyRepo = mock(ApiKeyRepository.class);
        when(keyRepo.save(any(ApiKeyEntity.class))).thenAnswer(inv -> {
            ApiKeyEntity e = inv.getArgument(0);
            if (e.getId() == null) {
                e.setId(88L);
            }
            return Mono.just(e);
        });
        when(keyRepo.findById(88L)).thenReturn(Mono.just(ApiKeyEntity.builder()
                .id(88L).tenantId(1L).keyPrefix("sk-aegis-test").status(1).build()));

        AtomicInteger reloadCount = new AtomicInteger(0);
        ObjectProvider<ConfigChangeNotifier> notifierProvider = mock(ObjectProvider.class);
        when(notifierProvider.getIfAvailable()).thenReturn(() -> {
            reloadCount.incrementAndGet();
            return Mono.empty();
        });

        AdminManagementController controller = new AdminManagementController(
                mock(TenantRepository.class),
                keyRepo,
                mock(ModelChannelRepository.class),
                mock(RouteRuleRepository.class),
                mock(LlmCallLogRepository.class),
                notifierProvider,
                objectMapper
        );

        Map<String, Object> issued = controller.issueApiKey(
                new AdminManagementController.CreateApiKeyRequest(1L, List.of("mock-chat"), null)).block();
        assertNotNull(issued);
        String plainKey = (String) issued.get("plainApiKey");
        assertTrue(plainKey.startsWith("sk-aegis-"));

        ArgumentCaptor<ApiKeyEntity> savedCap = ArgumentCaptor.forClass(ApiKeyEntity.class);
        verify(keyRepo).save(savedCap.capture());
        assertEquals(AdminManagementController.sha256Hex(plainKey), savedCap.getValue().getKeyHash());
        assertNotEquals(plainKey, savedCap.getValue().getKeyHash());
        assertEquals(1, reloadCount.get());

        Map<String, Object> revoked = controller.revokeApiKey(88L).block();
        assertNotNull(revoked);
        assertEquals("revoked", revoked.get("status"));
        assertEquals(2, reloadCount.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void kafkaConsumerDeserializesEventAndForwardsToBatchWriter() throws Exception {
        CallLogBatchWriter writer = mock(CallLogBatchWriter.class);
        ObjectProvider<CallLogBatchWriter> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(writer);

        KafkaCallLogConsumer consumer = new KafkaCallLogConsumer(objectMapper, provider);
        LlmCallEvent ev = new LlmCallEvent(
                "trace-kafka-1", 1L, "mock-chat", "local-mock-primary",
                200, true, 50, 300, 20, 40, BigDecimal.ZERO, false, null, Instant.now()
        );

        consumer.onMessage(objectMapper.writeValueAsString(ev));
        verify(writer, times(1)).enqueue(argThat(e -> "trace-kafka-1".equals(e.traceId()) && e.promptTokens() == 20));
    }

    @Test
    @SuppressWarnings("unchecked")
    void observabilityHydrationReplaysMysqlLogsInChronologicalOrderAndInfersStages() {
        GatewayProperties props = new GatewayProperties();
        props.getPersistence().setEnabled(true);
        props.getPersistence().setHydrateLimit(100);

        AsyncCallEventPublisher publisher = new AsyncCallEventPublisher();
        LlmCallLogRepository repo = mock(LlmCallLogRepository.class);

        LocalDateTime t1 = LocalDateTime.now().minusMinutes(3);
        LocalDateTime t2 = LocalDateTime.now().minusMinutes(2);
        LocalDateTime t3 = LocalDateTime.now().minusMinutes(1);

        // findRecent 按 id DESC 返回（最新在前）
        LlmCallLogEntity newestRateLimit = LlmCallLogEntity.builder()
                .id(3L).traceId("trace-3").tenantId(1L).logicalModel("mock-chat")
                .httpStatus(429).streamMode(0).totalLatencyMs(2).promptTokens(0).completionTokens(0)
                .costAmount(BigDecimal.ZERO).cacheHit(0).errorMsg("Rate limit exceeded").createdAt(t3).build();
        LlmCallLogEntity middleCacheHit = LlmCallLogEntity.builder()
                .id(2L).traceId("trace-2").tenantId(1L).logicalModel("mock-chat")
                .httpStatus(200).streamMode(1).ttftMs(3).totalLatencyMs(12).promptTokens(0).completionTokens(0)
                .costAmount(BigDecimal.ZERO).cacheHit(1).createdAt(t2).build();
        LlmCallLogEntity oldestUpstream = LlmCallLogEntity.builder()
                .id(1L).traceId("trace-1").tenantId(1L).logicalModel("reasoning-pro").actualChannelId(101L)
                .httpStatus(200).streamMode(1).ttftMs(294).totalLatencyMs(1200).promptTokens(100).completionTokens(300)
                .costAmount(new BigDecimal("0.000700")).cacheHit(0).createdAt(t1).build();

        when(repo.findRecent(100)).thenReturn(Flux.just(newestRateLimit, middleCacheHit, oldestUpstream));

        ObjectProvider<LlmCallLogRepository> repoProvider = mock(ObjectProvider.class);
        when(repoProvider.getIfAvailable()).thenReturn(repo);

        ObservabilityHydrationService hydrationService = new ObservabilityHydrationService(props, publisher, repoProvider);
        Integer count = hydrationService.hydrateFromDatabase(id -> id == 101L ? "db-deepseek-pro" : null).block();

        assertEquals(3, count);
        Map<String, Object> summary = publisher.getMetricsStore().getSummary();
        assertEquals(3L, summary.get("totalRequests"));
        assertEquals(2L, summary.get("successRequests"));
        assertEquals(1L, summary.get("cacheHitRequests"));
        assertEquals(1L, summary.get("blockedRequests"));
        assertEquals(400L, summary.get("totalTokens"));

        // 最新的一条（trace-3）应位于 recentEvents 队首，且最老的 upstream 记录应还原真实通道名 db-deepseek-pro
        List<LlmCallEvent> recent = publisher.getMetricsStore().getRecentEvents(10);
        assertEquals(3, recent.size());
        assertEquals("trace-3", recent.get(0).traceId());
        assertEquals(LlmCallEvent.Stage.RATE_LIMIT, recent.get(0).stage());
        assertEquals("semantic-cache", recent.get(1).actualChannel());
        assertEquals(LlmCallEvent.Stage.CACHE, recent.get(1).stage());
        assertEquals("db-deepseek-pro", recent.get(2).actualChannel());
        assertEquals(LlmCallEvent.Stage.UPSTREAM, recent.get(2).stage());
    }
}
