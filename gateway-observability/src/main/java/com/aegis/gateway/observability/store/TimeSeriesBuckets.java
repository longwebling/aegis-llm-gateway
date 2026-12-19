package com.aegis.gateway.observability.store;

import com.aegis.gateway.observability.event.LlmCallEvent;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 固定步长的时间分桶环形缓冲（默认 10s × 360 = 最近 1 小时）。
 * <p>
 * 每个桶记录请求数、成功/失败、缓存命中、按 Stage 拦截数，以及固定边界延迟直方图，
 * 以 O(1) 写入近似计算任意窗口的 P50/P95，无需保存原始样本。
 * 所有方法以 {@code synchronized} 保护：写入来自单线程异步 worker，读取来自管理接口，竞争极低。
 */
public class TimeSeriesBuckets {

    /** 延迟直方图上边界（ms），最后一档为溢出桶。 */
    static final long[] LATENCY_BOUNDS = {25, 50, 100, 150, 200, 300, 500, 800, 1200, 2000, 3000, 5000, 10000};

    private final int stepSeconds;
    private final int capacity;
    private final Bucket[] ring;

    public TimeSeriesBuckets() {
        this(10, 360);
    }

    public TimeSeriesBuckets(int stepSeconds, int capacity) {
        this.stepSeconds = stepSeconds;
        this.capacity = capacity;
        this.ring = new Bucket[capacity];
    }

    public int getStepSeconds() {
        return stepSeconds;
    }

    public synchronized void record(LlmCallEvent event, long epochSecond) {
        Bucket b = bucketFor(epochSecond / stepSeconds);
        if (b == null) {
            return;
        }
        b.requests++;
        if (event.isSuccess()) {
            b.success++;
        } else {
            b.errors++;
        }
        if (event.cacheHit()) {
            b.cacheHits++;
        }
        if (event.stage() != null && event.stage().isBlocking()) {
            b.blocked[event.stage().ordinal()]++;
        }
        long latency = Math.max(0L, event.totalLatencyMs());
        b.totalLatencySum += latency;
        if (event.isSuccess() && event.totalLatencyMs() >= 0) {
            b.latencyHist[histIndex(event.totalLatencyMs())]++;
        }
        if (event.ttftMs() >= 0) {
            b.ttftSum += event.ttftMs();
            b.ttftCount++;
        }
        long prompt = Math.max(0, event.promptTokens());
        long completion = Math.max(0, event.completionTokens());
        b.promptTokens += prompt;
        b.completionTokens += completion;
        b.tokens += prompt + completion;
        if (event.costAmount() != null && event.costAmount().signum() > 0) {
            b.costAmount = b.costAmount.add(event.costAmount());
        }
        if (event.logicalModel() != null) {
            b.modelCounts.merge(event.logicalModel(), 1L, Long::sum);
        }
    }

    /**
     * 返回最近 windowSeconds 的对齐序列，每个点覆盖 stepSeconds（必须为桶步长整数倍）。
     */
    public synchronized Map<String, Object> snapshot(int windowSeconds, int requestedStep, long nowEpochSecond) {
        int step = Math.max(stepSeconds, (requestedStep / stepSeconds) * stepSeconds);
        int bucketsPerPoint = step / stepSeconds;
        int points = Math.max(1, Math.min(windowSeconds, capacity * stepSeconds) / step);

        long currentIdx = nowEpochSecond / stepSeconds;
        long firstIdx = currentIdx - (long) points * bucketsPerPoint + 1;

        List<Long> ts = new ArrayList<>(points);
        List<Long> requests = new ArrayList<>(points);
        List<Long> success = new ArrayList<>(points);
        List<Long> errors = new ArrayList<>(points);
        List<Long> cacheHits = new ArrayList<>(points);
        List<Long> blocked = new ArrayList<>(points);
        List<Long> tokens = new ArrayList<>(points);
        List<Double> rps = new ArrayList<>(points);
        List<Long> p50 = new ArrayList<>(points);
        List<Long> p95 = new ArrayList<>(points);
        List<Long> avgTtft = new ArrayList<>(points);

        for (int p = 0; p < points; p++) {
            long[] hist = new long[LATENCY_BOUNDS.length + 1];
            long req = 0, ok = 0, err = 0, hit = 0, blk = 0, tok = 0, ttftSum = 0, ttftCnt = 0;
            long startIdx = firstIdx + (long) p * bucketsPerPoint;
            for (int k = 0; k < bucketsPerPoint; k++) {
                Bucket b = peek(startIdx + k);
                if (b == null) {
                    continue;
                }
                req += b.requests;
                ok += b.success;
                err += b.errors;
                hit += b.cacheHits;
                tok += b.tokens;
                ttftSum += b.ttftSum;
                ttftCnt += b.ttftCount;
                for (long v : b.blocked) {
                    blk += v;
                }
                for (int i = 0; i < hist.length; i++) {
                    hist[i] += b.latencyHist[i];
                }
            }
            ts.add(startIdx * stepSeconds * 1000L);
            requests.add(req);
            success.add(ok);
            errors.add(err);
            cacheHits.add(hit);
            blocked.add(blk);
            tokens.add(tok);
            rps.add(Math.round(req * 100.0 / step) / 100.0);
            p50.add(percentile(hist, 0.50));
            p95.add(percentile(hist, 0.95));
            avgTtft.add(ttftCnt == 0 ? 0L : ttftSum / ttftCnt);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("stepSeconds", step);
        out.put("timestamps", ts);
        out.put("requests", requests);
        out.put("success", success);
        out.put("errors", errors);
        out.put("cacheHits", cacheHits);
        out.put("blocked", blocked);
        out.put("tokens", tokens);
        out.put("rps", rps);
        out.put("p50LatencyMs", p50);
        out.put("p95LatencyMs", p95);
        out.put("avgTtftMs", avgTtft);
        return out;
    }

    /** 最近 windowSeconds 内的全维度聚合摘要（供总览 15m / 1h 窗口切换精确展示）。 */
    public synchronized Map<String, Object> summaryOver(int windowSeconds, long nowEpochSecond) {
        long currentIdx = nowEpochSecond / stepSeconds;
        int n = Math.max(1, Math.min(capacity, windowSeconds / stepSeconds));

        long total = 0;
        long success = 0;
        long hits = 0;
        long ttftSum = 0;
        long ttftCnt = 0;
        long latencySum = 0;
        long promptTokens = 0;
        long completionTokens = 0;
        BigDecimal cost = BigDecimal.ZERO;
        long[] blockedArr = new long[LlmCallEvent.Stage.values().length];
        long[] hist = new long[LATENCY_BOUNDS.length + 1];
        Map<String, Long> perModel = new LinkedHashMap<>();

        for (long idx = currentIdx - n + 1; idx <= currentIdx; idx++) {
            Bucket b = peek(idx);
            if (b == null) {
                continue;
            }
            total += b.requests;
            success += b.success;
            hits += b.cacheHits;
            ttftSum += b.ttftSum;
            ttftCnt += b.ttftCount;
            latencySum += b.totalLatencySum;
            promptTokens += b.promptTokens;
            completionTokens += b.completionTokens;
            if (b.costAmount.signum() > 0) {
                cost = cost.add(b.costAmount);
            }
            for (int i = 0; i < blockedArr.length; i++) {
                blockedArr[i] += b.blocked[i];
            }
            for (int i = 0; i < hist.length; i++) {
                hist[i] += b.latencyHist[i];
            }
            b.modelCounts.forEach((m, cnt) -> perModel.merge(m, cnt, Long::sum));
        }

        double successRate = total == 0 ? 0.0
                : BigDecimal.valueOf((double) success / total).setScale(4, RoundingMode.HALF_UP).doubleValue();
        double cacheHitRate = total == 0 ? 0.0
                : BigDecimal.valueOf((double) hits / total).setScale(4, RoundingMode.HALF_UP).doubleValue();
        long avgTtft = ttftCnt == 0 ? 0L : ttftSum / ttftCnt;
        long avgLatency = total == 0 ? 0L : latencySum / total;

        Map<String, Long> blockedByStage = new LinkedHashMap<>();
        long blockedTotal = 0;
        for (LlmCallEvent.Stage s : LlmCallEvent.Stage.values()) {
            if (s.isBlocking()) {
                long v = blockedArr[s.ordinal()];
                blockedByStage.put(s.name(), v);
                blockedTotal += v;
            }
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("windowSeconds", n * stepSeconds);
        summary.put("totalRequests", total);
        summary.put("successRequests", success);
        summary.put("successRate", successRate);
        summary.put("cacheHitRequests", hits);
        summary.put("cacheHitRate", cacheHitRate);
        summary.put("avgTtftMs", avgTtft);
        summary.put("avgTotalLatencyMs", avgLatency);
        summary.put("p50LatencyMs", percentile(hist, 0.50));
        summary.put("p95LatencyMs", percentile(hist, 0.95));
        summary.put("requestsPerSecond", rateOver(Math.min(60, n * stepSeconds), nowEpochSecond));
        summary.put("totalPromptTokens", promptTokens);
        summary.put("totalCompletionTokens", completionTokens);
        summary.put("totalTokens", promptTokens + completionTokens);
        summary.put("totalCostAmount", cost.setScale(6, RoundingMode.HALF_UP));
        summary.put("blockedRequests", blockedTotal);
        summary.put("blockedByStage", blockedByStage);
        summary.put("requestsByModel", perModel);
        return summary;
    }

    /** 最近 windowSeconds 内的成功请求延迟分位数。 */
    public synchronized long percentileOver(int windowSeconds, double q, long nowEpochSecond) {
        long[] hist = new long[LATENCY_BOUNDS.length + 1];
        long currentIdx = nowEpochSecond / stepSeconds;
        int n = Math.max(1, Math.min(capacity, windowSeconds / stepSeconds));
        for (long idx = currentIdx - n + 1; idx <= currentIdx; idx++) {
            Bucket b = peek(idx);
            if (b != null) {
                for (int i = 0; i < hist.length; i++) {
                    hist[i] += b.latencyHist[i];
                }
            }
        }
        return percentile(hist, q);
    }

    /** 最近 windowSeconds 内的请求速率（req/s）。 */
    public synchronized double rateOver(int windowSeconds, long nowEpochSecond) {
        long currentIdx = nowEpochSecond / stepSeconds;
        int n = Math.max(1, Math.min(capacity, windowSeconds / stepSeconds));
        long total = 0;
        for (long idx = currentIdx - n + 1; idx <= currentIdx; idx++) {
            Bucket b = peek(idx);
            if (b != null) {
                total += b.requests;
            }
        }
        return Math.round(total * 100.0 / ((long) n * stepSeconds)) / 100.0;
    }

    public synchronized void clear() {
        for (int i = 0; i < capacity; i++) {
            ring[i] = null;
        }
    }

    // ---------------------------------------------------------------------

    private Bucket bucketFor(long idx) {
        int slot = (int) Math.floorMod(idx, (long) capacity);
        Bucket b = ring[slot];
        if (b != null && idx < b.index) {
            return null;
        }
        if (b == null || b.index != idx) {
            b = new Bucket(idx);
            ring[slot] = b;
        }
        return b;
    }

    private Bucket peek(long idx) {
        Bucket b = ring[(int) Math.floorMod(idx, (long) capacity)];
        return b != null && b.index == idx ? b : null;
    }

    static int histIndex(long latencyMs) {
        for (int i = 0; i < LATENCY_BOUNDS.length; i++) {
            if (latencyMs <= LATENCY_BOUNDS[i]) {
                return i;
            }
        }
        return LATENCY_BOUNDS.length;
    }

    /** 在命中的直方图区间内线性插值，返回近似分位数（ms）。 */
    static long percentile(long[] hist, double q) {
        long total = 0;
        for (long v : hist) {
            total += v;
        }
        if (total == 0) {
            return 0L;
        }
        double target = q * total;
        long cumulative = 0;
        for (int i = 0; i < hist.length; i++) {
            if (hist[i] == 0) {
                continue;
            }
            if (cumulative + hist[i] >= target) {
                long lower = i == 0 ? 0 : LATENCY_BOUNDS[i - 1];
                long upper = i < LATENCY_BOUNDS.length ? LATENCY_BOUNDS[i] : LATENCY_BOUNDS[LATENCY_BOUNDS.length - 1] * 2;
                double frac = (target - cumulative) / hist[i];
                return Math.round(lower + frac * (upper - lower));
            }
            cumulative += hist[i];
        }
        return LATENCY_BOUNDS[LATENCY_BOUNDS.length - 1];
    }

    private static final class Bucket {
        final long index;
        long requests;
        long success;
        long errors;
        long cacheHits;
        long promptTokens;
        long completionTokens;
        long tokens;
        long totalLatencySum;
        long ttftSum;
        long ttftCount;
        BigDecimal costAmount = BigDecimal.ZERO;
        final Map<String, Long> modelCounts = new HashMap<>();
        final long[] blocked = new long[LlmCallEvent.Stage.values().length];
        final long[] latencyHist = new long[LATENCY_BOUNDS.length + 1];

        Bucket(long index) {
            this.index = index;
        }
    }
}
