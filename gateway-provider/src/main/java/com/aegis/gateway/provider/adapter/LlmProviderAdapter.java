package com.aegis.gateway.provider.adapter;

import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatCompletionResponse;
import com.aegis.gateway.provider.model.ProviderChannelConfig;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

public interface LlmProviderAdapter {

    boolean supports(String providerType);

    Mono<ChatCompletionResponse> chatCompletion(ProviderChannelConfig channel, ChatCompletionRequest request);

    Flux<ServerSentEvent<String>> chatCompletionStream(ProviderChannelConfig channel, ChatCompletionRequest request);
}
