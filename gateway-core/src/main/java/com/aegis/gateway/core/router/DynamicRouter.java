package com.aegis.gateway.core.router;

import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.provider.model.ProviderChannelConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 动态路由器：根据逻辑模型名解析主/备通道候选列表，
 * 支持 WEIGHT（加权随机）、COST（千 Token 成本最低优先）与 LATENCY（实时平均延迟最低优先）三种策略。
 */
@Component
public class DynamicRouter {

    private final GatewayProperties gatewayProperties;
    private final AsyncCallEventPublisher eventPublisher;

    public DynamicRouter(GatewayProperties gatewayProperties) {
        this(gatewayProperties, null);
    }

    @Autowired
    public DynamicRouter(GatewayProperties gatewayProperties, AsyncCallEventPublisher eventPublisher) {
        this.gatewayProperties = gatewayProperties;
        this.eventPublisher = eventPublisher;
    }

    int firstTokenTimeoutMs(String logicalModel) {
        var rule = gatewayProperties.getRoutes().get(logicalModel);
        return rule == null ? 0 : rule.getTimeoutMs();
    }

    // 配置的主通道可能全部不可用，此时首位候选本身就是备用通道。
    boolean isPrimary(String logicalModel, String channelName) {
        var rule = gatewayProperties.getRoutes().get(logicalModel);
        return rule != null && rule.getPrimaryChannels() != null && rule.getPrimaryChannels().contains(channelName);
    }

    public List<ProviderChannelConfig> resolveCandidateChannels(String logicalModel) {
        GatewayProperties.RouteRuleConfig rule = gatewayProperties.getRoutes().get(logicalModel);
        if (rule == null) {
            throw new GatewayException(404, "MODEL_ROUTE_NOT_FOUND",
                    "No route configured for logical model: " + logicalModel);
        }

        List<ProviderChannelConfig> primaries = resolveByNames(rule.getPrimaryChannels());
        List<ProviderChannelConfig> fallbacks = resolveByNames(rule.getFallbackChannels());

        if ("COST".equalsIgnoreCase(rule.getStrategy())) {
            primaries.sort(Comparator.comparing(this::totalUnitPrice));
        } else if ("LATENCY".equalsIgnoreCase(rule.getStrategy())) {
            primaries.sort(Comparator.comparingLong(this::observedLatencyOrExplore));
        } else {
            primaries = orderByWeight(primaries);
        }

        LinkedHashSet<ProviderChannelConfig> ordered = new LinkedHashSet<>(primaries);
        ordered.addAll(fallbacks);

        if (ordered.isEmpty()) {
            throw new GatewayException(503, "NO_AVAILABLE_CHANNEL",
                    "No upstream channels configured for logical model: " + logicalModel);
        }
        return new ArrayList<>(ordered);
    }

    private List<ProviderChannelConfig> resolveByNames(List<String> names) {
        if (names == null || names.isEmpty()) {
            return new ArrayList<>();
        }
        List<ProviderChannelConfig> list = new ArrayList<>();
        for (String name : names) {
            ProviderChannelConfig cfg = gatewayProperties.getChannels().get(name);
            if (cfg != null) {
                if (cfg.getChannelName() == null || cfg.getChannelName().isBlank()) {
                    cfg.setChannelName(name);
                }
                list.add(cfg);
            }
        }
        return list;
    }

    private BigDecimal totalUnitPrice(ProviderChannelConfig cfg) {
        BigDecimal in = Objects.requireNonNullElse(cfg.getInputPricePer1k(), BigDecimal.ZERO);
        BigDecimal out = Objects.requireNonNullElse(cfg.getOutputPricePer1k(), BigDecimal.ZERO);
        return in.add(out);
    }

    /**
     * 尚无历史延迟样本的冷启动通道返回 0ms，优先获得探针流量建立延迟基线；
     * 有样本后按实时平均延迟升序选路。
     */
    private long observedLatencyOrExplore(ProviderChannelConfig cfg) {
        if (eventPublisher == null) {
            return 0L;
        }
        long avg = eventPublisher.getMetricsStore().getChannelAvgLatencyMs(cfg.getChannelName());
        return avg < 0 ? 0L : avg;
    }

    /**
     * 按权重加权抽取首位主通道，其余主通道保留作为后续候选。
     */
    private List<ProviderChannelConfig> orderByWeight(List<ProviderChannelConfig> channels) {
        if (channels.size() <= 1) {
            return channels;
        }
        List<ProviderChannelConfig> pool = new ArrayList<>(channels);
        List<ProviderChannelConfig> result = new ArrayList<>(channels.size());
        while (!pool.isEmpty()) {
            int totalWeight = pool.stream().mapToInt(c -> Math.max(1, c.getWeight())).sum();
            int roll = ThreadLocalRandom.current().nextInt(totalWeight);
            int acc = 0;
            int chosenIdx = 0;
            for (int i = 0; i < pool.size(); i++) {
                acc += Math.max(1, pool.get(i).getWeight());
                if (roll < acc) {
                    chosenIdx = i;
                    break;
                }
            }
            result.add(pool.remove(chosenIdx));
        }
        return result;
    }
}
