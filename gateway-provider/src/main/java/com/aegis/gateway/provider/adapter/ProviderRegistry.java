package com.aegis.gateway.provider.adapter;

import com.aegis.gateway.common.exception.GatewayException;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class ProviderRegistry {

    private final List<LlmProviderAdapter> adapters;

    public ProviderRegistry(List<LlmProviderAdapter> adapters) {
        this.adapters = adapters;
    }

    public LlmProviderAdapter getAdapter(String providerType) {
        return adapters.stream()
                .filter(adapter -> adapter.supports(providerType))
                .findFirst()
                .orElseThrow(() -> new GatewayException(400, "UNSUPPORTED_PROVIDER",
                        "No adapter found for providerType: " + providerType));
    }
}
