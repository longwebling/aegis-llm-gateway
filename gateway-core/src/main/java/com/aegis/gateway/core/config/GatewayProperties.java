package com.aegis.gateway.core.config;

import com.aegis.gateway.provider.model.ProviderChannelConfig;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.HashMap;
import java.util.Map;

/**
 * Week 1 本地配置路由映射（Week 2 将扩展为 MySQL + Redis 动态配置加载）。
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "aegis.gateway")
public class GatewayProperties {

    /**
     * 逻辑模型别名 -> 上游通道配置（例如 mock-chat / fast-chat / reasoning-pro）。
     */
    private Map<String, ProviderChannelConfig> routes = new HashMap<>();
}
