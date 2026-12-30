package com.aegis.gateway.core.observability;

import com.aegis.gateway.core.config.GatewayProperties;
import com.aegis.gateway.observability.entity.LlmCallLogEntity;
import com.aegis.gateway.observability.event.LlmCallEvent;
import com.aegis.gateway.observability.repository.LlmCallLogRepository;
import com.aegis.gateway.observability.store.ObservabilityMetricsStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

/**
 * 冷启动指标回放预热服务（Cold-Start Hydration）：
 * 网关启动并同步完 MySQL 通道映射后，从 llm_call_log 拉取最近历史记录按时间正序回放至内存 ObservabilityMetricsStore：
 * - 重启后网页控制台的总览 KPI、费用、分通道统计、最近 1 小时分桶曲线与审计列表自动恢复不归零；
 * - 仅写入内存聚合存储，绝不重复写库、不重复发 Kafka、不触发无意义的实时动画风暴。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ObservabilityHydrationService {

    private static final ZoneId CHINA_ZONE = ZoneId.of("Asia/Shanghai");

    private final GatewayProperties gatewayProperties;
    private final AsyncCallEventPublisher eventPublisher;
    private final ObjectProvider<LlmCallLogRepository> callLogRepositoryProvider;

    public Mono<Integer> hydrateFromDatabase(Function<Long, String> channelNameResolver) {
        if (!gatewayProperties.getPersistence().isEnabled()) {
            return Mono.just(0);
        }
        LlmCallLogRepository repo = callLogRepositoryProvider.getIfAvailable();
        if (repo == null) {
            return Mono.just(0);
        }

        int limit = Math.max(1, Math.min(gatewayProperties.getPersistence().getHydrateLimit(), 10_000));
        return repo.findRecent(limit)
                .collectList()
                .map(rows -> {
                    if (rows.isEmpty()) {
                        return 0;
                    }
                    // findRecent 按 id DESC 返回，反转为正序回放以保持 recentEvents 顺序与分桶准确
                    Collections.reverse(rows);
                    ObservabilityMetricsStore store = eventPublisher.getMetricsStore();
                    for (LlmCallLogEntity row : rows) {
                        store.record(toEvent(row, channelNameResolver));
                    }
                    log.info("Hydrated {} historical call logs from MySQL llm_call_log into ObservabilityMetricsStore", rows.size());
                    return rows.size();
                });
    }

    public LlmCallEvent toEvent(LlmCallLogEntity row, Function<Long, String> channelNameResolver) {
        boolean cacheHit = row.getCacheHit() != null && row.getCacheHit() == 1;
        int status = row.getHttpStatus() != null ? row.getHttpStatus() : 500;
        String errMsg = row.getErrorMsg();
        LlmCallEvent.Stage stage = resolveStage(row, cacheHit, status);

        String channelName;
        if (row.getActualChannelName() != null) {
            channelName = row.getActualChannelName();
        } else if (stage == LlmCallEvent.Stage.CACHE) {
            channelName = "semantic-cache";
        } else if (stage.isBlocking()) {
            channelName = "-";
        } else {
            String resolved = channelNameResolver != null && row.getActualChannelId() != null
                    ? channelNameResolver.apply(row.getActualChannelId()) : null;
            channelName = resolved != null ? resolved : (row.getLogicalModel() != null ? row.getLogicalModel() : "upstream");
        }

        Instant ts = row.getCreatedAt() != null
                ? row.getCreatedAt().atZone(CHINA_ZONE).toInstant()
                : Instant.now();

        return new LlmCallEvent(
                row.getTraceId() != null ? row.getTraceId() : "unknown",
                row.getTenantId() != null ? row.getTenantId() : 0L,
                row.getLogicalModel() != null ? row.getLogicalModel() : "unknown",
                channelName,
                status,
                row.getStreamMode() != null && row.getStreamMode() == 1,
                row.getTtftMs() != null ? row.getTtftMs().longValue() : -1L,
                row.getTotalLatencyMs() != null ? row.getTotalLatencyMs().longValue() : 0L,
                row.getPromptTokens() != null ? row.getPromptTokens() : 0,
                row.getCompletionTokens() != null ? row.getCompletionTokens() : 0,
                row.getCostAmount() != null ? row.getCostAmount() : BigDecimal.ZERO,
                cacheHit,
                errMsg,
                ts,
                stage,
                row.getEventStage() == null && row.getErrorCode() == null
                        ? inferErrorCode(stage, status) : row.getErrorCode()
        );
    }

    private LlmCallEvent.Stage resolveStage(LlmCallLogEntity row, boolean cacheHit, int status) {
        if (row.getEventStage() != null) {
            try {
                return LlmCallEvent.Stage.valueOf(row.getEventStage());
            } catch (IllegalArgumentException ignored) {
                // 新版本的未知阶段不能中断整批历史日志回放，按旧记录处理。
            }
        }
        String errMsg = row.getErrorMsg();
        if (cacheHit) {
            return LlmCallEvent.Stage.CACHE;
        }
        if (status >= 200 && status < 300) {
            return LlmCallEvent.Stage.UPSTREAM;
        }
        if (row.getActualChannelId() != null || (errMsg != null && errMsg.startsWith("Upstream "))) {
            return LlmCallEvent.Stage.UPSTREAM;
        }
        if (status == 401) {
            return LlmCallEvent.Stage.AUTH;
        }
        if (status == 403) {
            return LlmCallEvent.Stage.ACL;
        }
        if (status == 400) {
            return LlmCallEvent.Stage.GUARDRAIL;
        }
        if (status == 429) {
            if (errMsg != null && errMsg.contains("Upstream")) {
                return LlmCallEvent.Stage.UPSTREAM;
            }
            return LlmCallEvent.Stage.RATE_LIMIT;
        }
        if (status == 404 || status == 503) {
            return LlmCallEvent.Stage.ROUTER;
        }
        return LlmCallEvent.Stage.UPSTREAM;
    }

    private String inferErrorCode(LlmCallEvent.Stage stage, int status) {
        if (status >= 200 && status < 300) {
            return null;
        }
        return switch (stage) {
            case AUTH -> "INVALID_API_KEY";
            case ACL -> "MODEL_ACCESS_DENIED";
            case GUARDRAIL -> "PROMPT_INJECTION_DETECTED";
            case RATE_LIMIT -> "RATE_LIMIT_EXCEEDED";
            case ROUTER -> "MODEL_ROUTE_NOT_FOUND";
            default -> "UPSTREAM_ERROR";
        };
    }
}
