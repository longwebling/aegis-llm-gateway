package com.aegis.gateway.provider.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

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
    private int timeoutMs = 30000;
}
