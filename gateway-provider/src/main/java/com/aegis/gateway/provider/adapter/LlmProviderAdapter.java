package com.aegis.gateway.provider.adapter;

import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatCompletionResponse;
import com.aegis.gateway.common.dto.EmbeddingRequest;
import com.aegis.gateway.common.dto.EmbeddingResponse;
import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.provider.model.ProviderChannelConfig;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

public interface LlmProviderAdapter {

    boolean supports(String providerType);

    Mono<ChatCompletionResponse> chatCompletion(ProviderChannelConfig channel, ChatCompletionRequest request);

    Flux<ServerSentEvent<String>> chatCompletionStream(ProviderChannelConfig channel, ChatCompletionRequest request);

    default Mono<EmbeddingResponse> embeddings(ProviderChannelConfig channel, EmbeddingRequest request) {
        return Mono.error(new GatewayException(501, "EMBEDDING_NOT_SUPPORTED",
                "Provider adapter does not support /v1/embeddings for channel: " + channel.getChannelName()));
    }
}
