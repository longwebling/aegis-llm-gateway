package com.aegis.gateway.provider.adapter;

import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatCompletionResponse;
import com.aegis.gateway.common.dto.EmbeddingRequest;
import com.aegis.gateway.common.dto.EmbeddingResponse;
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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 通用 OpenAI 协议适配器：
 * - 兼容 OpenAI、DeepSeek（含 R1 reasoning_content）、通义千问兼容模式及本地 Mock LLM；
 * - 完整透传 Tool Calling（tools / tool_choice）；
 * - 流式模式自动补齐 stream_options.include_usage=true，确保各厂商尾帧返回真实 Token 用量；
 * - 支持 /v1/embeddings 向量化统一代理。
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
        ChatCompletionRequest upstreamReq = buildUpstreamChatRequest(request, channel.getActualModel(), false);
        String url = buildEndpointUrl(channel.getBaseUrl(), "/chat/completions");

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
        ChatCompletionRequest upstreamReq = buildUpstreamChatRequest(request, channel.getActualModel(), true);
        String url = buildEndpointUrl(channel.getBaseUrl(), "/chat/completions");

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

    @Override
    public Mono<EmbeddingResponse> embeddings(ProviderChannelConfig channel, EmbeddingRequest request) {
        EmbeddingRequest upstreamReq = EmbeddingRequest.builder()
                .model(channel.getActualModel())
                .input(request.getInput())
                .encodingFormat(request.getEncodingFormat())
                .dimensions(request.getDimensions())
                .user(request.getUser())
                .build();
        String url = buildEndpointUrl(channel.getBaseUrl(), "/embeddings");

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
                                "UPSTREAM_EMBEDDING_ERROR",
                                "Upstream [" + channel.getChannelName() + "] embeddings returned " + resp.statusCode().value() + ": " + body
                        ))))
                .bodyToMono(EmbeddingResponse.class)
                .timeout(Duration.ofMillis(channel.getTimeoutMs()));
    }

    private String buildEndpointUrl(String baseUrl, String path) {
        String normalized = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        return normalized + path;
    }

    public ChatCompletionRequest buildUpstreamChatRequest(ChatCompletionRequest origin, String actualModel, boolean stream) {
        Map<String, Object> streamOptions = origin.getStreamOptions();
        if (stream) {
            Map<String, Object> merged = streamOptions == null ? new LinkedHashMap<>() : new LinkedHashMap<>(streamOptions);
            merged.putIfAbsent("include_usage", true);
            streamOptions = merged;
        }
        return ChatCompletionRequest.builder()
                .model(actualModel)
                .messages(origin.getMessages())
                .temperature(origin.getTemperature())
                .topP(origin.getTopP())
                .maxTokens(origin.getMaxTokens())
                .stream(stream)
                .streamOptions(streamOptions)
                .tools(origin.getTools())
                .toolChoice(origin.getToolChoice())
                .user(origin.getUser())
                .build();
    }
}
