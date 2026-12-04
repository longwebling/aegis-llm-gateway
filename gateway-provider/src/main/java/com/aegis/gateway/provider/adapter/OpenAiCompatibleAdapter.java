package com.aegis.gateway.provider.adapter;

import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatCompletionResponse;
import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.provider.model.ProviderChannelConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Set;

/**
 * 通用 OpenAI 协议适配器：同时兼容 OpenAI、DeepSeek、通义千问兼容模式及本地 Mock LLM。
 */
@Slf4j
@Component
public class OpenAiCompatibleAdapter implements LlmProviderAdapter {

    private static final Set<String> SUPPORTED_TYPES = Set.of("openai", "deepseek", "qwen", "mock");
    private static final ParameterizedTypeReference<ServerSentEvent<String>> SSE_TYPE =
            new ParameterizedTypeReference<>() {};

    private final WebClient webClient;

    public OpenAiCompatibleAdapter(WebClient.Builder webClientBuilder) {
        this.webClient = webClientBuilder.build();
    }

    @Override
    public boolean supports(String providerType) {
        return providerType != null && SUPPORTED_TYPES.contains(providerType.toLowerCase());
    }

    @Override
    public Mono<ChatCompletionResponse> chatCompletion(ProviderChannelConfig channel, ChatCompletionRequest request) {
        ChatCompletionRequest upstreamReq = copyWithActualModel(request, channel.getActualModel(), false);
        String url = buildChatUrl(channel.getBaseUrl());

        return webClient.post()
                .uri(url)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + channel.getApiKey())
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(upstreamReq)
                .retrieve()
                .onStatus(HttpStatusCode::isError, resp -> resp.bodyToMono(String.class)
                        .defaultIfEmpty("")
                        .flatMap(body -> Mono.error(new GatewayException(
                                resp.statusCode().value(),
                                "UPSTREAM_ERROR",
                                "Upstream [" + channel.getChannelName() + "] returned " + resp.statusCode().value() + ": " + body
                        ))))
                .bodyToMono(ChatCompletionResponse.class)
                .timeout(Duration.ofMillis(channel.getTimeoutMs()));
    }

    @Override
    public Flux<ServerSentEvent<String>> chatCompletionStream(ProviderChannelConfig channel, ChatCompletionRequest request) {
        ChatCompletionRequest upstreamReq = copyWithActualModel(request, channel.getActualModel(), true);
        String url = buildChatUrl(channel.getBaseUrl());

        return webClient.post()
                .uri(url)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + channel.getApiKey())
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .bodyValue(upstreamReq)
                .retrieve()
                .onStatus(HttpStatusCode::isError, resp -> resp.bodyToMono(String.class)
                        .defaultIfEmpty("")
                        .flatMap(body -> Mono.error(new GatewayException(
                                resp.statusCode().value(),
                                "UPSTREAM_STREAM_ERROR",
                                "Upstream [" + channel.getChannelName() + "] stream failed: " + body
                        ))))
                .bodyToFlux(SSE_TYPE)
                .timeout(Duration.ofMillis(channel.getTimeoutMs()));
    }

    private String buildChatUrl(String baseUrl) {
        String normalized = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        return normalized + "/chat/completions";
    }

    private ChatCompletionRequest copyWithActualModel(ChatCompletionRequest origin, String actualModel, boolean stream) {
        return ChatCompletionRequest.builder()
                .model(actualModel)
                .messages(origin.getMessages())
                .temperature(origin.getTemperature())
                .topP(origin.getTopP())
                .maxTokens(origin.getMaxTokens())
                .stream(stream)
                .streamOptions(origin.getStreamOptions())
                .user(origin.getUser())
                .build();
    }
}
