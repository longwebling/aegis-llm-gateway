package com.aegis.gateway.core.router;

import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.provider.model.ProviderChannelConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 动态路由器：根据逻辑模型名解析主/备通道候选列表（支持 WEIGHT 权重与 COST 成本优先策略）。
 */
@Component
@RequiredArgsConstructor
public class DynamicRouter {

    private final GatewayProperties gatewayProperties;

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
