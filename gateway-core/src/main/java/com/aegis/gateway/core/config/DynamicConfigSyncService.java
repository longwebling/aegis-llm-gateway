package com.aegis.gateway.core.config;

import com.aegis.gateway.admin.entity.ApiKeyEntity;
import com.aegis.gateway.admin.entity.ModelChannelEntity;
import com.aegis.gateway.admin.entity.RouteRuleEntity;
import com.aegis.gateway.admin.entity.TenantEntity;
import com.aegis.gateway.admin.repository.ApiKeyRepository;
import com.aegis.gateway.admin.repository.ModelChannelRepository;
import com.aegis.gateway.admin.repository.RouteRuleRepository;
import com.aegis.gateway.admin.repository.TenantRepository;
import com.aegis.gateway.admin.service.ConfigChangeNotifier;
import com.aegis.gateway.core.observability.ObservabilityHydrationService;
import com.aegis.gateway.provider.model.ProviderChannelConfig;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 动态配置同步服务（MySQL R2DBC -> 内存热配置快照）：
 * - 应用启动及管理端每次 CRUD 变更后，从 MySQL 4 张治理表（tenant / api_key / model_channel / route_rule）
 *   异步拉取启用态配置并热更新 GatewayProperties；
 * - 保留 application.yml 初始种子作为兜底（若 MySQL 暂未连接或某逻辑模型仅在 yml 定义则平滑合并）；
 * - 同步维护 channelName -> channelId 映射，供 llm_call_log 写入准确的外键 ID。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DynamicConfigSyncService implements ConfigChangeNotifier {

    private final GatewayProperties gatewayProperties;
    private final ObjectProvider<TenantRepository> tenantRepositoryProvider;
    private final ObjectProvider<ApiKeyRepository> apiKeyRepositoryProvider;
    private final ObjectProvider<ModelChannelRepository> channelRepositoryProvider;
    private final ObjectProvider<RouteRuleRepository> routeRuleRepositoryProvider;
    private final ObjectProvider<ObservabilityHydrationService> hydrationServiceProvider;
    private final ObjectMapper objectMapper;

    private List<GatewayProperties.TenantConfig> yamlBaseTenants = List.of();
    private Map<String, ProviderChannelConfig> yamlBaseChannels = Map.of();
    private Map<String, GatewayProperties.RouteRuleConfig> yamlBaseRoutes = Map.of();

    private final ConcurrentHashMap<String, Long> channelNameToId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, String> channelIdToName = new ConcurrentHashMap<>();

    @PostConstruct
    void captureYamlBaseline() {
        this.yamlBaseTenants = new ArrayList<>(gatewayProperties.getTenants());
        this.yamlBaseChannels = new LinkedHashMap<>(gatewayProperties.getChannels());
        this.yamlBaseRoutes = new LinkedHashMap<>(gatewayProperties.getRoutes());
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        if (!gatewayProperties.getPersistence().isEnabled()) {
            log.info("MySQL persistence disabled; running purely on application.yml configuration");
            return;
        }
        reloadFromDatabase()
                .then(Mono.defer(() -> {
                    ObservabilityHydrationService hydration = hydrationServiceProvider.getIfAvailable();
                    return hydration != null ? hydration.hydrateFromDatabase(this::resolveChannelName).then() : Mono.empty();
                }))
                .doOnError(ex -> log.warn(
                        "Failed to sync initial config/logs from MySQL ({}). Falling back to application.yml defaults. "
                                + "Tip: verify MYSQL_USER / MYSQL_PASSWORD / MYSQL_DB env vars.", ex.getMessage()))
                .onErrorComplete()
                .subscribe();
    }

    @Override
    public Mono<Void> reloadFromDatabase() {
        if (!gatewayProperties.getPersistence().isEnabled()) {
            return Mono.error(new IllegalStateException("MySQL persistence is disabled"));
        }
        TenantRepository tenantRepo = tenantRepositoryProvider.getIfAvailable();
        ApiKeyRepository apiKeyRepo = apiKeyRepositoryProvider.getIfAvailable();
        ModelChannelRepository channelRepo = channelRepositoryProvider.getIfAvailable();
        RouteRuleRepository routeRepo = routeRuleRepositoryProvider.getIfAvailable();
        if (tenantRepo == null || apiKeyRepo == null || channelRepo == null || routeRepo == null) {
            return Mono.error(new IllegalStateException("Configuration repositories unavailable"));
        }

        Mono<List<TenantEntity>> tenantsMono = tenantRepo.findByStatus(1).collectList();
        Mono<List<ApiKeyEntity>> keysMono = apiKeyRepo.findByStatus(1).collectList();
        Mono<List<ModelChannelEntity>> channelsMono = channelRepo.findByStatus(1).collectList();
        Mono<List<RouteRuleEntity>> routesMono = routeRepo.findByStatus(1).collectList();

        return Mono.zip(tenantsMono, keysMono, channelsMono, routesMono)
                .doOnNext(tuple -> applyDatabaseSnapshot(
                        tuple.getT1(), tuple.getT2(), tuple.getT3(), tuple.getT4()))
                .then();
    }

    public void applyDatabaseSnapshot(List<TenantEntity> dbTenants,
                                      List<ApiKeyEntity> dbKeys,
                                      List<ModelChannelEntity> dbChannels,
                                      List<RouteRuleEntity> dbRoutes) {
        // 1. 合并通道池（以 MySQL 为准覆盖同名 yml 通道，并记录 channelId -> channelName 映射）
        Map<Long, String> idToChannelName = new HashMap<>();
        Map<String, ProviderChannelConfig> mergedChannels = new LinkedHashMap<>(yamlBaseChannels);
        channelNameToId.clear();
        channelIdToName.clear();

        for (ModelChannelEntity ch : dbChannels) {
            if (ch.getId() != null) {
                idToChannelName.put(ch.getId(), ch.getChannelName());
                channelNameToId.put(ch.getChannelName(), ch.getId());
                channelIdToName.put(ch.getId(), ch.getChannelName());
            }
            mergedChannels.put(ch.getChannelName(), ProviderChannelConfig.builder()
                    .channelName(ch.getChannelName())
                    .providerType(ch.getProviderType())
                    .baseUrl(ch.getBaseUrl())
                    .apiKey(ch.getEncryptedApiKey())
                    .actualModel(ch.getActualModel())
                    .weight(ch.getWeight() != null ? ch.getWeight() : 100)
                    .inputPricePer1k(ch.getInputPricePer1k())
                    .outputPricePer1k(ch.getOutputPricePer1k())
                    .timeoutMs(ch.getTimeoutMs() != null ? ch.getTimeoutMs() : 30000)
                    .build());
        }

        // 2. 合并动态路由规则（将 JSON channel_ids 翻译为 channelName 列表）
        Map<String, GatewayProperties.RouteRuleConfig> mergedRoutes = new LinkedHashMap<>(yamlBaseRoutes);
        for (RouteRuleEntity rr : dbRoutes) {
            List<String> primaries = resolveChannelNames(rr.getPrimaryChannelIds(), idToChannelName);
            List<String> fallbacks = resolveChannelNames(rr.getFallbackChannelIds(), idToChannelName);
            if (primaries.isEmpty() && fallbacks.isEmpty()) {
                continue;
            }
            mergedRoutes.put(rr.getLogicalModel(), GatewayProperties.RouteRuleConfig.builder()
                    .strategy(rr.getStrategy() != null ? rr.getStrategy() : "WEIGHT")
                    .primaryChannels(primaries)
                    .fallbackChannels(fallbacks)
                    .timeoutMs(rr.getTimeoutMs() != null ? rr.getTimeoutMs() : 15000)
                    .enableCache(rr.getEnableCache() == null || rr.getEnableCache() == 1)
                    .build());
        }

        // 3. 合并租户与有效 API Key（过滤过期 Key；若库中尚无 Key 则保留 yml 开发 Key 兜底）
        Map<Long, TenantEntity> tenantById = new HashMap<>();
        for (TenantEntity t : dbTenants) {
            if (t.getId() != null) {
                tenantById.put(t.getId(), t);
            }
        }

        LocalDateTime now = LocalDateTime.now();
        List<GatewayProperties.TenantConfig> mergedTenants = new ArrayList<>();
        Set<String> dbKeyHashes = new HashSet<>();

        for (ApiKeyEntity key : dbKeys) {
            if (key.getExpireAt() != null && key.getExpireAt().isBefore(now)) {
                continue;
            }
            TenantEntity tenant = tenantById.get(key.getTenantId());
            if (tenant == null) {
                continue;
            }
            List<String> allowed = parseStringList(key.getAllowedModels());
            mergedTenants.add(GatewayProperties.TenantConfig.builder()
                    .tenantId(tenant.getId())
                    .name(tenant.getName())
                    .apiKey(key.getKeyHash())
                    .rpmLimit(tenant.getRpmLimit() != null ? tenant.getRpmLimit() : 60)
                    .tpmLimit(tenant.getTpmLimit() != null ? tenant.getTpmLimit() : 100_000L)
                    .allowedModels(allowed)
                    .build());
            if (key.getKeyHash() != null) {
                dbKeyHashes.add(key.getKeyHash().toLowerCase());
            }
        }

        // 保留 application.yml 开发 Key（如未被库内同哈希覆盖），确保本地开箱联调不断裂
        for (GatewayProperties.TenantConfig base : yamlBaseTenants) {
            String baseHash = base.getApiKey() != null
                    ? com.aegis.gateway.admin.controller.AdminManagementController.sha256Hex(base.getApiKey()).toLowerCase()
                    : "";
            if (!dbKeyHashes.contains(baseHash)) {
                mergedTenants.add(base);
            }
        }

        gatewayProperties.setChannels(mergedChannels);
        gatewayProperties.setRoutes(mergedRoutes);
        gatewayProperties.setTenants(mergedTenants);
        gatewayProperties.getRoutingRevision().incrementAndGet();

        log.info("Synced dynamic gateway config from MySQL | tenants={} | apiKeys={} | channels={} | routes={}",
                dbTenants.size(), dbKeys.size(), dbChannels.size(), dbRoutes.size());
    }

    public Long resolveChannelId(String channelName) {
        return channelName == null ? null : channelNameToId.get(channelName);
    }

    public String resolveChannelName(Long channelId) {
        return channelId == null ? null : channelIdToName.get(channelId);
    }

    private List<String> resolveChannelNames(String jsonIds, Map<Long, String> idToName) {
        if (jsonIds == null || jsonIds.isBlank()) {
            return List.of();
        }
        try {
            List<Long> ids = objectMapper.readValue(jsonIds, new TypeReference<>() {});
            List<String> names = new ArrayList<>();
            for (Long id : ids) {
                String name = idToName.get(id);
                if (name != null) {
                    names.add(name);
                }
            }
            return names;
        } catch (Exception ex) {
            log.warn("Failed to parse channel ID list JSON '{}': {}", jsonIds, ex.getMessage());
            return List.of();
        }
    }

    private List<String> parseStringList(String json) {
        if (json == null || json.isBlank()) {
            return List.of("*");
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return List.of("*");
        }
    }
}
