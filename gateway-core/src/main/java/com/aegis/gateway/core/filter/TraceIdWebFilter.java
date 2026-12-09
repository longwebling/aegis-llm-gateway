package com.aegis.gateway.core.filter;

import com.aegis.gateway.common.constant.GatewayConstants;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.UUID;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdWebFilter implements WebFilter {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String traceId = exchange.getRequest().getHeaders().getFirst(GatewayConstants.TRACE_ID_HEADER);
        if (traceId == null || traceId.isBlank()) {
            traceId = UUID.randomUUID().toString().replace("-", "");
        }
        exchange.getAttributes().put(GatewayConstants.TRACE_ID_ATTR, traceId);
        exchange.getAttributes().put(GatewayConstants.START_NANOS_ATTR, System.nanoTime());
        exchange.getResponse().getHeaders().set(GatewayConstants.TRACE_ID_HEADER, traceId);
        return chain.filter(exchange);
    }
}
