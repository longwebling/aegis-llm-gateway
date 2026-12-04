package com.aegis.gateway.provider.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProviderChannelConfig {
    private String channelName;
    private String providerType; // openai, deepseek, qwen, mock
    private String baseUrl;
    private String apiKey;
    private String actualModel;
    @Builder.Default
    private int weight = 100;
    @Builder.Default
    private BigDecimal inputPricePer1k = BigDecimal.ZERO;
    @Builder.Default
    private BigDecimal outputPricePer1k = BigDecimal.ZERO;
    @Builder.Default
    private int timeoutMs = 30000;
}
