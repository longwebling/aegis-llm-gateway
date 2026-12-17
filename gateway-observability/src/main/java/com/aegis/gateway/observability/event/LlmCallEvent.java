package com.aegis.gateway.observability.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 异步投递至 MQ 的大模型调用审计事件（Week 3 接入 Kafka/RocketMQ 消费落盘）。
 * <p>
 * {@code stage} 表示请求在网关链路中完成/止步于哪一层，用于监控大盘的实时链路动画与拦截分布统计；
 * {@code errorCode} 为网关标准错误码（如 PROMPT_INJECTION_DETECTED / RPM_LIMIT_EXCEEDED）。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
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
        Instant timestamp,
        Stage stage,
        String errorCode
) {

    /**
     * 网关请求链路阶段（与实际执行顺序一致）：鉴权 → ACL → 护栏 → 语义缓存 → 限流 → 路由 → 上游。
     */
    public enum Stage {
        AUTH, ACL, GUARDRAIL, CACHE, RATE_LIMIT, ROUTER, UPSTREAM;

        /** 是否属于网关本地拦截（请求未到达上游）。 */
        public boolean isBlocking() {
            return this != CACHE && this != UPSTREAM;
        }
    }

    public LlmCallEvent {
        if (stage == null) {
            stage = cacheHit ? Stage.CACHE : Stage.UPSTREAM;
        }
    }

    /**
     * 兼容旧调用点：根据 cacheHit 自动推断 stage（CACHE / UPSTREAM）。
     */
    public LlmCallEvent(String traceId, Long tenantId, String logicalModel, String actualChannel,
                        int httpStatus, boolean streamMode, long ttftMs, long totalLatencyMs,
                        int promptTokens, int completionTokens, BigDecimal costAmount,
                        boolean cacheHit, String errorMsg, Instant timestamp) {
        this(traceId, tenantId, logicalModel, actualChannel, httpStatus, streamMode, ttftMs,
                totalLatencyMs, promptTokens, completionTokens, costAmount, cacheHit, errorMsg,
                timestamp, null, null);
    }

    /**
     * 构造网关本地拦截事件（未产生上游调用与费用）。
     */
    public static LlmCallEvent blocked(String traceId, Long tenantId, String logicalModel, int httpStatus,
                                       boolean streamMode, long latencyMs, Stage stage,
                                       String errorCode, String errorMsg) {
        return new LlmCallEvent(traceId, tenantId, logicalModel, "-", httpStatus, streamMode,
                -1, latencyMs, 0, 0, BigDecimal.ZERO, false, errorMsg, Instant.now(), stage, errorCode);
    }

    public boolean isSuccess() {
        return httpStatus >= 200 && httpStatus < 300;
    }
}
