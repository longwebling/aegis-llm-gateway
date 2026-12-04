package com.aegis.gateway.core.controller;

import com.aegis.gateway.common.constant.GatewayConstants;
import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.exception.GatewayException;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.provider.adapter.LlmProviderAdapter;
import com.aegis.gateway.provider.adapter.ProviderRegistry;
import com.aegis.gateway.provider.model.ProviderChannelConfig;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;

import java.util.concurrent.atomic.AtomicLong;

@Slf4j
@RestController
@RequestMapping("/v1")
@RequiredArgsConstructor
public class ChatCompletionController {

    private final GatewayProperties gatewayProperties;
    private final ProviderRegistry providerRegistry;

    @PostMapping(value = "/chat/completions", produces = {MediaType.APPLICATION_JSON_VALUE, MediaType.TEXT_EVENT_STREAM_VALUE})
    public Object chatCompletions(@Valid @RequestBody ChatCompletionRequest request, ServerWebExchange exchange) {
        String traceId = String.valueOf(exchange.getAttributes().get(GatewayConstants.TRACE_ID_ATTR));
        ProviderChannelConfig channel = resolveChannel(request.getModel());
        LlmProviderAdapter adapter = providerRegistry.getAdapter(channel.getProviderType());
        long startNanos = System.nanoTime();

        if (request.isStreamEnabled()) {
            exchange.getResponse().getHeaders().setContentType(MediaType.TEXT_EVENT_STREAM);
            AtomicLong firstTokenNanos = new AtomicLong(-1L);

            return adapter.chatCompletionStream(channel, request)
                    .doOnNext(event -> firstTokenNanos.compareAndSet(-1L, System.nanoTime()))
                    .doOnComplete(() -> {
                        long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                        long ttftMs = firstTokenNanos.get() > 0 ? (firstTokenNanos.get() - startNanos) / 1_000_000 : -1;
                        log.info("[traceId={}] Stream completed | model={} -> channel={} | ttft={}ms | total={}ms",
                                traceId, request.getModel(), channel.getChannelName(), ttftMs, totalMs);
                    })
                    .doOnCancel(() -> log.warn("[traceId={}] Client disconnected early; upstream subscription cancelled | channel={}",
                            traceId, channel.getChannelName()));
        }

        return adapter.chatCompletion(channel, request)
                .doOnSuccess(resp -> {
                    long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                    log.info("[traceId={}] Chat completed | model={} -> channel={} | total={}ms",
                            traceId, request.getModel(), channel.getChannelName(), totalMs);
                });
    }

    private ProviderChannelConfig resolveChannel(String logicalModel) {
        ProviderChannelConfig channel = gatewayProperties.getRoutes().get(logicalModel);
        if (channel == null) {
            throw new GatewayException(404, "MODEL_ROUTE_NOT_FOUND",
                    "No route configured for logical model: " + logicalModel);
        }
        return channel;
    }
}
