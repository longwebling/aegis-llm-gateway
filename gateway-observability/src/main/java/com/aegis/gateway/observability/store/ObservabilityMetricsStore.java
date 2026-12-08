package com.aegis.gateway.observability.store;

import com.aegis.gateway.observability.event.LlmCallEvent;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 异步可观测指标聚合存储：
 * 维护全局与分模型的请求数、成功率、语义缓存命中率、平均 TTFT、Token 消耗与估算费用，
 * 同时保留最近 100 条调用明细供管理大盘实时查询。
 */
public class ObservabilityMetricsStore {

    private static final int MAX_RECENT_EVENTS = 100;

    private final AtomicLong totalRequests = new AtomicLong();
    private final AtomicLong successRequests = new AtomicLong();
    private final AtomicLong cacheHitRequests = new AtomicLong();
    private final AtomicLong totalTtftMs = new AtomicLong();
    private final AtomicLong ttftCount = new AtomicLong();
    private final AtomicLong totalLatencyMs = new AtomicLong();
    private final AtomicLong totalPromptTokens = new AtomicLong();
    private final AtomicLong totalCompletionTokens = new AtomicLong();
    private final AtomicReference<BigDecimal> totalCost = new AtomicReference<>(BigDecimal.ZERO);

    private final ConcurrentHashMap<String, AtomicLong> modelCounts = new ConcurrentHashMap<>();
    private final Deque<LlmCallEvent> recentEvents = new ArrayDeque<>(MAX_RECENT_EVENTS);

    public void record(LlmCallEvent event) {
        totalRequests.incrementAndGet();
        if (event.httpStatus() >= 200 && event.httpStatus() < 300) {
            successRequests.incrementAndGet();
        }
        if (event.cacheHit()) {
            cacheHitRequests.incrementAndGet();
        }
        if (event.ttftMs() >= 0) {
            totalTtftMs.addAndGet(event.ttftMs());
            ttftCount.incrementAndGet();
        }
        totalLatencyMs.addAndGet(Math.max(0L, event.totalLatencyMs()));
        totalPromptTokens.addAndGet(Math.max(0, event.promptTokens()));
        totalCompletionTokens.addAndGet(Math.max(0, event.completionTokens()));

        if (event.costAmount() != null && event.costAmount().compareTo(BigDecimal.ZERO) > 0) {
            totalCost.updateAndGet(cur -> cur.add(event.costAmount()));
        }

        if (event.logicalModel() != null) {
            modelCounts.computeIfAbsent(event.logicalModel(), k -> new AtomicLong()).incrementAndGet();
        }

        synchronized (recentEvents) {
            if (recentEvents.size() >= MAX_RECENT_EVENTS) {
                recentEvents.removeLast();
            }
            recentEvents.addFirst(event);
        }
    }

    public Map<String, Object> getSummary() {
        long total = totalRequests.get();
        long success = successRequests.get();
        long hits = cacheHitRequests.get();
        long tCount = ttftCount.get();

        double successRate = total == 0 ? 0.0 : round4((double) success / total);
        double cacheHitRate = total == 0 ? 0.0 : round4((double) hits / total);
        long avgTtft = tCount == 0 ? 0L : totalTtftMs.get() / tCount;
        long avgLatency = total == 0 ? 0L : totalLatencyMs.get() / total;

        Map<String, Long> perModel = new LinkedHashMap<>();
        modelCounts.forEach((k, v) -> perModel.put(k, v.get()));

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalRequests", total);
        summary.put("successRequests", success);
        summary.put("successRate", successRate);
        summary.put("cacheHitRequests", hits);
        summary.put("cacheHitRate", cacheHitRate);
        summary.put("avgTtftMs", avgTtft);
        summary.put("avgTotalLatencyMs", avgLatency);
        summary.put("totalPromptTokens", totalPromptTokens.get());
        summary.put("totalCompletionTokens", totalCompletionTokens.get());
        summary.put("totalTokens", totalPromptTokens.get() + totalCompletionTokens.get());
        summary.put("totalCostAmount", totalCost.get().setScale(6, RoundingMode.HALF_UP));
        summary.put("requestsByModel", perModel);
        return summary;
    }

    public List<LlmCallEvent> getRecentEvents(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, MAX_RECENT_EVENTS));
        synchronized (recentEvents) {
            List<LlmCallEvent> list = new ArrayList<>(Math.min(safeLimit, recentEvents.size()));
            int count = 0;
            for (LlmCallEvent e : recentEvents) {
                if (count++ >= safeLimit) {
                    break;
                }
                list.add(e);
            }
            return list;
        }
    }

    public void reset() {
        totalRequests.set(0);
        successRequests.set(0);
        cacheHitRequests.set(0);
        totalTtftMs.set(0);
        ttftCount.set(0);
        totalLatencyMs.set(0);
        totalPromptTokens.set(0);
        totalCompletionTokens.set(0);
        totalCost.set(BigDecimal.ZERO);
        modelCounts.clear();
        synchronized (recentEvents) {
            recentEvents.clear();
        }
    }

    private double round4(double val) {
        return BigDecimal.valueOf(val).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }
}
