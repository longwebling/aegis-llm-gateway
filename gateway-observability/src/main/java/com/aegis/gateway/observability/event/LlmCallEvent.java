package com.aegis.gateway.observability.event;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 异步投递至 MQ 的大模型调用审计事件（Week 3 接入 Kafka/RocketMQ 消费落盘）。
 */
public record LlmCallEvent(
        String traceId,
        Long tenantId,
        String logicalModel,
        String actualChannel,
        int httpStatus,
        boolean streamMode,
        long ttftMs,
        long totalLatencyMs,
        int promptTokens,
        int completionTokens,
        BigDecimal costAmount,
        boolean cacheHit,
        String errorMsg,
        Instant timestamp
) {
}
