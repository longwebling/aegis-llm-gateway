package com.aegis.gateway.core.filter;

import com.aegis.gateway.common.constant.GatewayConstants;
import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.observability.event.LlmCallEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;

/**
 * 租户与平台 API Key 鉴权过滤器：
 * 屏蔽上游真实密钥，仅允许携带有效平台 Key（sk-aegis-xxx）的请求进入 /v1/**。
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
@RequiredArgsConstructor
public class ApiKeyAuthWebFilter implements WebFilter {

    private final GatewayProperties gatewayProperties;
    private final ObjectMapper objectMapper;
    private final AsyncCallEventPublisher eventPublisher;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        if (!path.startsWith("/v1/")) {
            return chain.filter(exchange);
        }

        if (!gatewayProperties.isAuthEnabled()) {
            GatewayProperties.TenantConfig fallbackTenant = gatewayProperties.getTenants().stream()
                    .findFirst()
                    .orElseGet(() -> GatewayProperties.TenantConfig.builder()
                            .tenantId(0L)
                            .name("anonymous")
                            .rpmLimit(600)
                            .tpmLimit(1_000_000L)
                            .build());
            exchange.getAttributes().put(GatewayConstants.TENANT_ATTR, fallbackTenant);
            return chain.filter(exchange);
        }

        String authHeader = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return writeUnauthorized(exchange, "MISSING_API_KEY", "Missing Authorization Bearer API Key");
        }

        String rawKey = authHeader.substring(7).trim();
        String incomingHash = sha256Hex(rawKey);

        Optional<GatewayProperties.TenantConfig> matched = gatewayProperties.getTenants().stream()
                .filter(t -> t.getApiKey() != null &&
                        (t.getApiKey().equals(rawKey) || t.getApiKey().equalsIgnoreCase(incomingHash)))
                .findFirst();

        if (matched.isEmpty()) {
            log.warn("[traceId={}] Rejected invalid API key", exchange.getAttributes().get(GatewayConstants.TRACE_ID_ATTR));
            return writeUnauthorized(exchange, "INVALID_API_KEY", "Invalid platform API Key");
        }

        exchange.getAttributes().put(GatewayConstants.TENANT_ATTR, matched.get());
        return chain.filter(exchange);
    }

    private Mono<Void> writeUnauthorized(ServerWebExchange exchange, String code, String message) {
        Object start = exchange.getAttributes().get(GatewayConstants.START_NANOS_ATTR);
        long latencyMs = start instanceof Long s ? (System.nanoTime() - s) / 1_000_000 : 0L;
        eventPublisher.publish(LlmCallEvent.blocked(
                String.valueOf(exchange.getAttributes().get(GatewayConstants.TRACE_ID_ATTR)), null, "-",
                HttpStatus.UNAUTHORIZED.value(), false, latencyMs, LlmCallEvent.Stage.AUTH, code, message));
        exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(Map.of(
                    "error", Map.of("code", code, "message", message)
            ));
        } catch (JsonProcessingException e) {
            bytes = ("{\"error\":{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}}")
                    .getBytes(StandardCharsets.UTF_8);
        }
        DataBuffer buffer = exchange.getResponse().bufferFactory().wrap(bytes);
        return exchange.getResponse().writeWith(Mono.just(buffer));
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
