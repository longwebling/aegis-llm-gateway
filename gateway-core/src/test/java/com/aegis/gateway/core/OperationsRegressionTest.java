package com.aegis.gateway.core;

import com.aegis.gateway.admin.controller.AdminManagementController;
import com.aegis.gateway.admin.entity.ApiKeyEntity;
import com.aegis.gateway.admin.entity.TenantEntity;
import com.aegis.gateway.admin.repository.ApiKeyRepository;
import com.aegis.gateway.admin.repository.ModelChannelRepository;
import com.aegis.gateway.admin.repository.RouteRuleRepository;
import com.aegis.gateway.admin.repository.TenantRepository;
import com.aegis.gateway.admin.service.ConfigChangeNotifier;
import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.core.config.DynamicConfigSyncService;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.observability.ObservabilityHydrationService;
import com.aegis.gateway.observability.entity.LlmCallLogEntity;
import com.aegis.gateway.observability.event.LlmCallEvent;
import com.aegis.gateway.observability.repository.LlmCallLogRepository;
import com.aegis.gateway.observability.sink.CallLogBatchWriter;
import com.aegis.gateway.observability.store.TimeSeriesBuckets;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OperationsRegressionTest {
    private final StaticListableBeanFactory beans = new StaticListableBeanFactory();
    private final ObjectMapper mapper = new ObjectMapper();

    private AdminManagementController admin(TenantRepository tenants, ApiKeyRepository keys) {
        return new AdminManagementController(tenants, keys, null, null, null,
                beans.getBeanProvider(ConfigChangeNotifier.class), mapper);
    }

    @Test
    void missingNotifierOrRepositoriesCannotReportSuccessfulReload() {
        StepVerifier.create(admin(null, null).manualReload())
                .expectErrorMatches(ex -> ex instanceof GatewayException ge && ge.getHttpStatus() == 503)
                .verify();
        beans.addBean("sync", new DynamicConfigSyncService(new GatewayProperties(),
                beans.getBeanProvider(TenantRepository.class), beans.getBeanProvider(ApiKeyRepository.class),
                beans.getBeanProvider(ModelChannelRepository.class), beans.getBeanProvider(RouteRuleRepository.class),
                beans.getBeanProvider(ObservabilityHydrationService.class), mapper));
        StepVerifier.create(admin(null, null).manualReload())
                .expectErrorMatches(ex -> ex instanceof GatewayException ge && ge.getHttpStatus() == 503)
                .verify();
    }

    @Test
    void savedKeyIsReturnedOnceEvenWhenReloadFailsAndRevocationIsPending() {
        var repo = mock(ApiKeyRepository.class);
        when(repo.save(any(ApiKeyEntity.class))).thenAnswer(invocation -> {
            ApiKeyEntity row = invocation.getArgument(0);
            row.setId(17L);
            return Mono.just(row);
        });
        when(repo.findById(17L)).thenReturn(Mono.just(ApiKeyEntity.builder()
                .id(17L).keyPrefix("prefix").status(1).build()));
        beans.addBean("sync", (ConfigChangeNotifier) () -> Mono.error(new IllegalStateException("offline")));
        var controller = admin(null, repo);
        var issued = controller.issueApiKey(new AdminManagementController.CreateApiKeyRequest(1L, null, null)).block();
        assertNotNull(issued);
        assertTrue(issued.get("plainApiKey").toString().startsWith("sk-aegis-"));
        assertEquals(true, issued.get("saved"));
        assertEquals(false, issued.get("applied"));
        var revoked = controller.revokeApiKey(17L).block();
        assertNotNull(revoked);
        assertEquals(true, revoked.get("saved"));
        assertEquals(false, revoked.get("applied"));
        assertNotEquals("revoked", revoked.get("status"));
        verify(repo, times(2)).save(any(ApiKeyEntity.class));
    }

    @Test
    void tenantResponseRetainsFieldsAndReportsWhetherTheSavedUpdateWasApplied() {
        var tenants = mock(TenantRepository.class);
        when(tenants.save(any(TenantEntity.class))).thenAnswer(invocation -> Mono.just((TenantEntity) invocation.getArgument(0)));
        beans.addBean("sync", (ConfigChangeNotifier) () -> { throw new IllegalStateException("offline"); });
        var client = WebTestClient.bindToController(admin(tenants, null)).build();
        for (boolean applied : List.of(false, true)) {
            if (applied) {
                beans.addBean("sync", (ConfigChangeNotifier) Mono::empty);
            }
            client.post().uri("/admin/manage/tenants").bodyValue(TenantEntity.builder().name("demo").build())
                    .exchange().expectStatus().isOk().expectBody()
                    .jsonPath("$.name").isEqualTo("demo")
                    .jsonPath("$.saved").isEqualTo(true)
                    .jsonPath("$.applied").isEqualTo(applied);
        }
    }

    @Test
    void replayKeepsTheOriginalStageChannelAndErrorCodeWithoutGuessingFromTheMessage() {
        var repo = beans.getBeanProvider(LlmCallLogRepository.class);
        var hydration = new ObservabilityHydrationService(new GatewayProperties(), null, repo);
        var writer = new CallLogBatchWriter(mock(LlmCallLogRepository.class));
        try {
            var upstream = new LlmCallEvent("u", 1L, "m", "yaml-only", 429, false, -1, 12, 0, 0,
                    BigDecimal.ZERO, false, "busy", Instant.now(), LlmCallEvent.Stage.UPSTREAM, "VENDOR_BUSY");
            var blocked = LlmCallEvent.blocked("b", 1L, "m", 429, false, 1,
                    LlmCallEvent.Stage.RATE_LIMIT, "TPM_LIMIT_EXCEEDED", "busy");
            for (var original : List.of(upstream, blocked)) {
                var replay = hydration.toEvent(writer.toEntity(original), id -> null);
                assertEquals(original.stage(), replay.stage());
                assertEquals(original.actualChannel(), replay.actualChannel());
                assertEquals(original.errorCode(), replay.errorCode());
                assertEquals(original.errorMsg(), replay.errorMsg());
            }
            var legacy = LlmCallLogEntity.builder().httpStatus(400)
                    .errorMsg("Upstream [yaml-only] returned 400: invalid parameter").build();
            assertEquals(LlmCallEvent.Stage.UPSTREAM, hydration.toEvent(legacy, id -> null).stage());
        } finally {
            writer.shutdown();
        }
    }

    @Test
    void nonDivisibleStepsKeepTheOldestPartialPointAndUseItsTrueDurationForRates() {
        var buckets = new TimeSeriesBuckets(10, 6);
        var denied = LlmCallEvent.blocked("b", 1L, "m", 429, false, 0,
                LlmCallEvent.Stage.RATE_LIMIT, "TPM_LIMIT_EXCEEDED", "busy");
        buckets.record(denied, 550);
        buckets.record(denied, 560);
        buckets.record(denied, 600);
        assertEquals(2L, buckets.summaryOver(50, 600).get("totalRequests"));
        var series = buckets.snapshot(50, 30, 600);
        assertEquals(List.of(1L, 1L), series.get("requests"));
        assertEquals(List.of(0.05, 0.03), series.get("rps"));
        assertEquals(List.of(560_000L, 580_000L), series.get("timestamps"));
        assertEquals(50, buckets.snapshot(50, Integer.MAX_VALUE, 600).get("stepSeconds"));
    }
}
