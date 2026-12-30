package com.aegis.gateway.core.config;

import com.aegis.gateway.provider.model.ProviderChannelConfig;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

@Data
@Configuration
@ConfigurationProperties(prefix = "aegis.gateway")
public class GatewayProperties {

    /**
     * 是否强制开启平台 API Key 鉴权（默认 true）。
     */
    private boolean authEnabled = true;

    /**
     * 限流配置：mode 支持 redis / memory；fallbackToMemory 控制 Redis 不可用时是否优雅降级。
     */
    private RateLimitConfig rateLimit = new RateLimitConfig();

    /**
     * 语义缓存配置（Week 3）。
     */
    private SemanticCacheConfig semanticCache = new SemanticCacheConfig();

    /**
     * 安全护栏配置（Week 3）。
     */
    private GuardrailConfig guardrail = new GuardrailConfig();

    /**
     * MySQL R2DBC 持久化配置。
     */
    private PersistenceConfig persistence = new PersistenceConfig();

    /**
     * 可观测与 Kafka 异步解耦配置。
     */
    private ObservabilityConfig observability = new ObservabilityConfig();

    /**
     * 租户与平台凭证配置。
     */
    private List<TenantConfig> tenants = new ArrayList<>();

    /**
     * 上游模型通道池：channelName -> ProviderChannelConfig。
     */
    private Map<String, ProviderChannelConfig> channels = new HashMap<>();

    /**
     * 动态路由策略：logicalModel -> RouteRuleConfig。
     */
    private Map<String, RouteRuleConfig> routes = new HashMap<>();

    /** 成功发布配置后递增。旧请求即使晚到，也只能写入此前版本的缓存。 */
    private final AtomicLong routingRevision = new AtomicLong();

    @Data
    public static class RateLimitConfig {
        private boolean enabled = true;
        private String mode = "redis"; // redis | memory
        private boolean fallbackToMemoryOnError = true;
        private int defaultEstimatedCompletionTokens = 256;
    }

    @Data
    public static class SemanticCacheConfig {
        private boolean enabled = true;
        private double similarityThreshold = 0.85;
        private long ttlSeconds = 3600;
        private int maxEntries = 1000;
    }

    @Data
    public static class GuardrailConfig {
        private boolean enabled = true;
        private boolean blockPromptInjection = true;
        private boolean redactInputPii = true;
        private boolean redactOutputPii = true;
        private int streamWindowSize = 24;
        private int streamMaxHoldSize = 128;
    }

    @Data
    public static class PersistenceConfig {
        private boolean enabled = true;
        private int hydrateLimit = 2000;
    }

    @Data
    public static class ObservabilityConfig {
        private boolean kafkaEnabled = false;
        private String kafkaTopic = "aegis.llm.call.events";
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TenantConfig {
        private Long tenantId;
        private String name;
        private String apiKey;
        @Builder.Default
        private int rpmLimit = 60;
        @Builder.Default
        private long tpmLimit = 100_000L;
        @Builder.Default
        private List<String> allowedModels = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RouteRuleConfig {
        @Builder.Default
        private String strategy = "WEIGHT"; // WEIGHT | COST
        @Builder.Default
        private List<String> primaryChannels = new ArrayList<>();
        @Builder.Default
        private List<String> fallbackChannels = new ArrayList<>();
        @Builder.Default
        private int timeoutMs = 15000;
        @Builder.Default
        private boolean enableCache = true;
    }
}
