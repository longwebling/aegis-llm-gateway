package com.aegis.gateway.admin.controller;

import com.aegis.gateway.admin.entity.ApiKeyEntity;
import com.aegis.gateway.admin.entity.ModelChannelEntity;
import com.aegis.gateway.admin.entity.RouteRuleEntity;
import com.aegis.gateway.admin.entity.TenantEntity;
import com.aegis.gateway.admin.repository.ApiKeyRepository;
import com.aegis.gateway.admin.repository.ModelChannelRepository;
import com.aegis.gateway.admin.repository.RouteRuleRepository;
import com.aegis.gateway.admin.repository.TenantRepository;
import com.aegis.gateway.admin.service.ConfigChangeNotifier;
import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.observability.entity.LlmCallLogEntity;
import com.aegis.gateway.observability.repository.LlmCallLogRepository;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理面动态 CRUD 接口（真实落盘 MySQL 5 张表，变更后自动触发网关热刷新）。
 */
@Slf4j
@RestController
@RequestMapping("/admin/manage")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "aegis.gateway.persistence.enabled", havingValue = "true", matchIfMissing = true)
public class AdminManagementController {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final TenantRepository tenantRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final ModelChannelRepository modelChannelRepository;
    private final RouteRuleRepository routeRuleRepository;
    private final LlmCallLogRepository callLogRepository;
    private final ObjectProvider<ConfigChangeNotifier> configChangeNotifier;
    private final ObjectMapper objectMapper;

    /** 保留原有响应字段。数据库写入成功后，单独告知客户端本实例是否已完成热刷新。 */
    public record ConfigUpdate<T>(@JsonUnwrapped T value, boolean saved, boolean applied) {
    }

    // ==================== 1. 租户管理 ====================

    @GetMapping("/tenants")
    public Flux<TenantEntity> listTenants() {
        return tenantRepository.findAll();
    }

    @PostMapping("/tenants")
    public Mono<ConfigUpdate<TenantEntity>> createTenant(@RequestBody TenantEntity req) {
        LocalDateTime now = LocalDateTime.now();
        TenantEntity entity = TenantEntity.builder()
                .name(req.getName())
                .status(req.getStatus() != null ? req.getStatus() : 1)
                .rpmLimit(req.getRpmLimit() != null ? req.getRpmLimit() : 60)
                .tpmLimit(req.getTpmLimit() != null ? req.getTpmLimit() : 100_000L)
                .monthlyBudget(req.getMonthlyBudget() != null ? req.getMonthlyBudget() : new BigDecimal("100.0000"))
                .createdAt(now)
                .updatedAt(now)
                .build();
        return tenantRepository.save(entity).flatMap(this::reloadAfterSave);
    }

    // ==================== 2. 平台 API Key 签发与吊销 ====================

    @GetMapping("/api-keys")
    public Flux<ApiKeyEntity> listApiKeys() {
        return apiKeyRepository.findAll();
    }

    public record CreateApiKeyRequest(Long tenantId, List<String> allowedModels, LocalDateTime expireAt) {
    }

    @PostMapping("/api-keys")
    public Mono<Map<String, Object>> issueApiKey(@RequestBody CreateApiKeyRequest req) {
        if (req.tenantId() == null) {
            return Mono.error(new GatewayException(400, "INVALID_TENANT_ID", "tenantId is required"));
        }
        String rawKey = generatePlatformApiKey();
        String keyHash = sha256Hex(rawKey);
        String keyPrefix = rawKey.substring(0, Math.min(16, rawKey.length()));
        List<String> models = (req.allowedModels() == null || req.allowedModels().isEmpty())
                ? List.of("*") : req.allowedModels();

        String allowedModelsJson;
        try {
            allowedModelsJson = objectMapper.writeValueAsString(models);
        } catch (Exception e) {
            allowedModelsJson = "[\"*\"]";
        }

        ApiKeyEntity entity = ApiKeyEntity.builder()
                .tenantId(req.tenantId())
                .keyHash(keyHash)
                .keyPrefix(keyPrefix)
                .allowedModels(allowedModelsJson)
                .expireAt(req.expireAt())
                .status(1)
                .createdAt(LocalDateTime.now())
                .build();

        return apiKeyRepository.save(entity)
                .flatMap(this::reloadAfterSave)
                .map(update -> {
                    ApiKeyEntity saved = update.value();
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("id", saved.getId());
                    result.put("tenantId", saved.getTenantId());
                    result.put("keyPrefix", saved.getKeyPrefix());
                    result.put("plainApiKey", rawKey); // 仅在签发时返回一次明文，库内仅存 SHA-256 哈希
                    result.put("allowedModels", models);
                    result.put("status", saved.getStatus());
                    result.put("saved", update.saved());
                    result.put("applied", update.applied());
                    return result;
                });
    }

    @DeleteMapping("/api-keys/{id}")
    public Mono<Map<String, Object>> revokeApiKey(@PathVariable Long id) {
        return apiKeyRepository.findById(id)
                .switchIfEmpty(Mono.error(new GatewayException(404, "API_KEY_NOT_FOUND", "API key not found: " + id)))
                .flatMap(existing -> {
                    existing.setStatus(0);
                    return apiKeyRepository.save(existing);
                })
                .flatMap(this::reloadAfterSave)
                .map(update -> Map.<String, Object>of(
                        "status", update.applied() ? "revoked" : "pending_reload",
                        "id", update.value().getId(), "keyPrefix", update.value().getKeyPrefix(),
                        "saved", update.saved(), "applied", update.applied()));
    }

    // ==================== 3. 上游模型通道管理 ====================

    @GetMapping("/channels")
    public Flux<ModelChannelEntity> listChannels() {
        return modelChannelRepository.findAll();
    }

    @PostMapping("/channels")
    public Mono<ConfigUpdate<ModelChannelEntity>> upsertChannel(@RequestBody ModelChannelEntity req) {
        LocalDateTime now = LocalDateTime.now();
        return modelChannelRepository.findByChannelName(req.getChannelName())
                .defaultIfEmpty(ModelChannelEntity.builder().createdAt(now).build())
                .flatMap(entity -> {
                    entity.setChannelName(req.getChannelName());
                    entity.setProviderType(req.getProviderType());
                    entity.setBaseUrl(req.getBaseUrl());
                    entity.setEncryptedApiKey(req.getEncryptedApiKey());
                    entity.setActualModel(req.getActualModel());
                    entity.setWeight(req.getWeight() != null ? req.getWeight() : 100);
                    entity.setInputPricePer1k(req.getInputPricePer1k() != null ? req.getInputPricePer1k() : BigDecimal.ZERO);
                    entity.setOutputPricePer1k(req.getOutputPricePer1k() != null ? req.getOutputPricePer1k() : BigDecimal.ZERO);
                    entity.setTimeoutMs(req.getTimeoutMs() != null ? req.getTimeoutMs() : 30000);
                    entity.setStatus(req.getStatus() != null ? req.getStatus() : 1);
                    entity.setUpdatedAt(now);
                    return modelChannelRepository.save(entity);
                })
                .flatMap(this::reloadAfterSave);
    }

    @PatchMapping("/channels/{id}/status")
    public Mono<ConfigUpdate<ModelChannelEntity>> updateChannelStatus(@PathVariable Long id, @RequestParam Integer status) {
        return modelChannelRepository.findById(id)
                .switchIfEmpty(Mono.error(new GatewayException(404, "CHANNEL_NOT_FOUND", "Channel not found: " + id)))
                .flatMap(ch -> {
                    ch.setStatus(status);
                    ch.setUpdatedAt(LocalDateTime.now());
                    return modelChannelRepository.save(ch);
                })
                .flatMap(this::reloadAfterSave);
    }

    // ==================== 4. 动态路由策略管理 ====================

    @GetMapping("/routes")
    public Flux<RouteRuleEntity> listRoutes() {
        return routeRuleRepository.findAll();
    }

    @PostMapping("/routes")
    public Mono<ConfigUpdate<RouteRuleEntity>> upsertRoute(@RequestBody RouteRuleEntity req) {
        LocalDateTime now = LocalDateTime.now();
        return routeRuleRepository.findByLogicalModel(req.getLogicalModel())
                .defaultIfEmpty(RouteRuleEntity.builder().createdAt(now).build())
                .flatMap(entity -> {
                    entity.setLogicalModel(req.getLogicalModel());
                    entity.setStrategy(req.getStrategy() != null ? req.getStrategy() : "WEIGHT");
                    entity.setPrimaryChannelIds(req.getPrimaryChannelIds() != null ? req.getPrimaryChannelIds() : "[]");
                    entity.setFallbackChannelIds(req.getFallbackChannelIds() != null ? req.getFallbackChannelIds() : "[]");
                    entity.setTimeoutMs(req.getTimeoutMs() != null ? req.getTimeoutMs() : 15000);
                    entity.setEnableCache(req.getEnableCache() != null ? req.getEnableCache() : 1);
                    entity.setStatus(req.getStatus() != null ? req.getStatus() : 1);
                    entity.setUpdatedAt(now);
                    return routeRuleRepository.save(entity);
                })
                .flatMap(this::reloadAfterSave);
    }

    // ==================== 5. 持久化历史调用日志查询 & 手动热刷新 ====================

    @GetMapping("/logs")
    public Flux<LlmCallLogEntity> queryPersistedLogs(@RequestParam(defaultValue = "50") int limit,
                                                     @RequestParam(required = false) Long tenantId) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        if (tenantId != null) {
            return callLogRepository.findRecentByTenant(tenantId, safeLimit);
        }
        return callLogRepository.findRecent(safeLimit);
    }

    @PostMapping("/reload")
    public Mono<Map<String, String>> manualReload() {
        return triggerReload().thenReturn(Map.of("status", "ok", "message", "Gateway config reloaded from MySQL"));
    }

    private <T> Mono<ConfigUpdate<T>> reloadAfterSave(T saved) {
        return triggerReload().thenReturn(true).onErrorReturn(false)
                .map(applied -> new ConfigUpdate<>(saved, true, applied));
    }

    private Mono<Void> triggerReload() {
        return Mono.defer(() -> {
            ConfigChangeNotifier notifier = configChangeNotifier.getIfAvailable();
            if (notifier == null) {
                return Mono.error(new IllegalStateException("Config change notifier unavailable"));
            }
            return notifier.reloadFromDatabase();
        }).doOnError(ex -> log.warn("Config hot-reload failed: {}", ex.getMessage()))
          .onErrorMap(ex -> new GatewayException(503, "CONFIG_RELOAD_FAILED",
                  "Gateway configuration could not be reloaded from MySQL"));
    }

    private String generatePlatformApiKey() {
        byte[] bytes = new byte[16];
        SECURE_RANDOM.nextBytes(bytes);
        return "sk-aegis-" + HexFormat.of().formatHex(bytes);
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
