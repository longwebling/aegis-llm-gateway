package com.aegis.gateway.observability.store;

import com.aegis.gateway.observability.event.LlmCallEvent;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;

/**
 * 异步可观测指标聚合存储：
 * 维护全局与分模型的请求数、成功率、语义缓存命中率、平均 TTFT、Token 消耗与估算费用，
 * 按链路阶段（Stage）统计的拦截分布、分通道统计，以及 10s 粒度的最近 1 小时时间序列；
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
    private final Map<LlmCallEvent.Stage, LongAdder> stageCounts = new EnumMap<>(LlmCallEvent.Stage.class);
    private final ConcurrentHashMap<String, ChannelStats> channelStats = new ConcurrentHashMap<>();
    private final TimeSeriesBuckets timeSeries = new TimeSeriesBuckets();
    private final Deque<LlmCallEvent> recentEvents = new ArrayDeque<>(MAX_RECENT_EVENTS);

    public ObservabilityMetricsStore() {
        for (LlmCallEvent.Stage s : LlmCallEvent.Stage.values()) {
            stageCounts.put(s, new LongAdder());
        }
    }

    public void record(LlmCallEvent event) {
        totalRequests.incrementAndGet();
        if (event.isSuccess()) {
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
        stageCounts.get(event.stage()).increment();

        if (event.stage() == LlmCallEvent.Stage.UPSTREAM && event.actualChannel() != null) {
            channelStats.computeIfAbsent(event.actualChannel(), k -> new ChannelStats()).record(event);
        }

        long epochSecond = (event.timestamp() != null ? event.timestamp() : Instant.now()).getEpochSecond();
        timeSeries.record(event, epochSecond);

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
        long now = Instant.now().getEpochSecond();

        double successRate = total == 0 ? 0.0 : round4((double) success / total);
        double cacheHitRate = total == 0 ? 0.0 : round4((double) hits / total);
        long avgTtft = tCount == 0 ? 0L : totalTtftMs.get() / tCount;
        long avgLatency = total == 0 ? 0L : totalLatencyMs.get() / total;

        Map<String, Long> perModel = new LinkedHashMap<>();
        modelCounts.forEach((k, v) -> perModel.put(k, v.get()));

        Map<String, Long> blockedByStage = new LinkedHashMap<>();
        long blockedTotal = 0;
        for (LlmCallEvent.Stage s : LlmCallEvent.Stage.values()) {
            if (s.isBlocking()) {
                long v = stageCounts.get(s).sum();
                blockedByStage.put(s.name(), v);
                blockedTotal += v;
            }
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalRequests", total);
        summary.put("successRequests", success);
        summary.put("successRate", successRate);
        summary.put("cacheHitRequests", hits);
        summary.put("cacheHitRate", cacheHitRate);
        summary.put("avgTtftMs", avgTtft);
        summary.put("avgTotalLatencyMs", avgLatency);
        summary.put("p50LatencyMs", timeSeries.percentileOver(300, 0.50, now));
        summary.put("p95LatencyMs", timeSeries.percentileOver(300, 0.95, now));
        summary.put("requestsPerSecond", timeSeries.rateOver(60, now));
        summary.put("totalPromptTokens", totalPromptTokens.get());
        summary.put("totalCompletionTokens", totalCompletionTokens.get());
        summary.put("totalTokens", totalPromptTokens.get() + totalCompletionTokens.get());
        summary.put("totalCostAmount", totalCost.get().setScale(6, RoundingMode.HALF_UP));
        summary.put("blockedRequests", blockedTotal);
        summary.put("blockedByStage", blockedByStage);
        summary.put("requestsByModel", perModel);
        return summary;
    }

    public Map<String, Object> getSummary(int windowSeconds) {
        return timeSeries.summaryOver(windowSeconds, Instant.now().getEpochSecond());
    }

    public Map<String, Object> getTimeSeries(int windowSeconds, int stepSeconds) {
        return timeSeries.snapshot(windowSeconds, stepSeconds, Instant.now().getEpochSecond());
    }

    public List<Map<String, Object>> getChannelStats() {
        List<Map<String, Object>> list = new ArrayList<>();
        channelStats.forEach((name, s) -> list.add(s.toMap(name)));
        list.sort((a, b) -> Long.compare((long) b.get("requests"), (long) a.get("requests")));
        return list;
    }

    /**
     * 获取指定上游通道的实时平均耗时（ms），无历史样本时返回 -1（供 LATENCY 动态路由使用）。
     */
    public long getChannelAvgLatencyMs(String channelName) {
        if (channelName == null) {
            return -1L;
        }
        ChannelStats stats = channelStats.get(channelName);
        if (stats == null) {
            return -1L;
        }
        long req = stats.requests.sum();
        return req == 0 ? -1L : stats.latencySum.sum() / req;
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
        stageCounts.values().forEach(LongAdder::reset);
        channelStats.clear();
        timeSeries.clear();
        synchronized (recentEvents) {
            recentEvents.clear();
        }
    }

    private double round4(double val) {
        return BigDecimal.valueOf(val).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }

    /** 分通道累计统计（仅统计真实到达上游的调用）。 */
    private static final class ChannelStats {
        private final LongAdder requests = new LongAdder();
        private final LongAdder errors = new LongAdder();
        private final LongAdder latencySum = new LongAdder();
        private final LongAdder tokens = new LongAdder();
        private final AtomicReference<BigDecimal> cost = new AtomicReference<>(BigDecimal.ZERO);
        private volatile long lastSeenEpochMs;

        void record(LlmCallEvent e) {
            requests.increment();
            if (!e.isSuccess()) {
                errors.increment();
            }
            latencySum.add(Math.max(0L, e.totalLatencyMs()));
            tokens.add(Math.max(0, e.promptTokens()) + Math.max(0, e.completionTokens()));
            if (e.costAmount() != null && e.costAmount().signum() > 0) {
                cost.updateAndGet(c -> c.add(e.costAmount()));
            }
            lastSeenEpochMs = e.timestamp() != null ? e.timestamp().toEpochMilli() : System.currentTimeMillis();
        }

        Map<String, Object> toMap(String name) {
            long req = requests.sum();
            long err = errors.sum();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("channelName", name);
            m.put("requests", req);
            m.put("errors", err);
            m.put("errorRate", req == 0 ? 0.0 : BigDecimal.valueOf((double) err / req).setScale(4, RoundingMode.HALF_UP).doubleValue());
            m.put("avgLatencyMs", req == 0 ? 0L : latencySum.sum() / req);
            m.put("tokens", tokens.sum());
            m.put("costAmount", cost.get().setScale(6, RoundingMode.HALF_UP));
            m.put("lastSeenEpochMs", lastSeenEpochMs);
            return m;
        }
    }
}
