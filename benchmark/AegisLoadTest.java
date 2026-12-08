import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 零外部依赖的 JDK 21 虚拟线程并发压测工具：
 * 直接运行：java benchmark/AegisLoadTest.java
 *
 * 自动依次对比三组核心指标并输出可直接贴入 README/简历的 Markdown 表格：
 * 1. 直连 Mock LLM (基线)
 * 2. 经 Aegis 网关（禁用语义缓存，测网关自身开销）
 * 3. 经 Aegis 网关（开启语义缓存，测高频问答收益）
 */
public class AegisLoadTest {

    private static final String GATEWAY_URL = "http://localhost:8080/v1/chat/completions";
    private static final String MOCK_URL = "http://localhost:8089/v1/chat/completions";
    private static final String API_KEY = "sk-aegis-dev-123456";

    private static final int CONCURRENCY = 40;
    private static final int TOTAL_REQUESTS = 200;

    private static final List<String> HOT_PROMPTS = List.of(
            "Java垃圾回收机制原理是什么？",
            "Redis持久化RDB和AOF的区别是什么？",
            "Spring WebFlux为什么适合AI网关场景？",
            "MySQL索引失效的常见场景有哪些？",
            "Kafka如何保证消息不丢失？"
    );

    public static void main(String[] args) throws Exception {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        System.out.println("=== Aegis LLM Gateway 并发对比压测 (concurrency=" + CONCURRENCY + ", requests=" + TOTAL_REQUESTS + ") ===\n");

        BenchResult baseline = runScenario(client, "1. 直连 Mock LLM (基线)", MOCK_URL, true, false, false);
        BenchResult noCache = runScenario(client, "2. 经网关 (关闭缓存)", GATEWAY_URL, false, true, false);
        BenchResult withCache = runScenario(client, "3. 经网关 (开启语义缓存)", GATEWAY_URL, false, false, true);

        System.out.println("\n### 压测结果对比表（可直接复制到 README / 简历）\n");
        System.out.println("| 压测场景 | 总请求 | 成功率 | 吞吐 (QPS) | Avg 延迟 | P50 延迟 | P95 延迟 | P99 延迟 | 缓存命中率 |");
        System.out.println("| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |");
        printRow(baseline);
        printRow(noCache);
        printRow(withCache);

        double overheadMs = Math.max(0.0, noCache.avgMs - baseline.avgMs);
        System.out.printf("%n> 网关纯代理额外平均延迟开销约为: %.2f ms%n", overheadMs);
    }

    private static BenchResult runScenario(HttpClient client,
                                           String name,
                                           String url,
                                           boolean isBaseline,
                                           boolean noCacheHeader,
                                           boolean useHotPrompts) throws Exception {
        System.out.println("正在执行: " + name + " ...");
        List<Long> latencies = Collections.synchronizedList(new ArrayList<>(TOTAL_REQUESTS));
        AtomicInteger success = new AtomicInteger();
        AtomicInteger cacheHits = new AtomicInteger();

        // 若测试语义缓存，先预热 5 个高频问题
        if (useHotPrompts) {
            for (String p : HOT_PROMPTS) {
                sendOnce(client, url, isBaseline, false, p);
            }
        }

        long suiteStart = System.nanoTime();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var semaphore = new java.util.concurrent.Semaphore(CONCURRENCY);
            List<Future<Void>> futures = new ArrayList<>(TOTAL_REQUESTS);

            for (int i = 0; i < TOTAL_REQUESTS; i++) {
                final int idx = i;
                futures.add(executor.submit((Callable<Void>) () -> {
                    semaphore.acquire();
                    try {
                        String prompt = useHotPrompts
                                ? HOT_PROMPTS.get(ThreadLocalRandom.current().nextInt(HOT_PROMPTS.size()))
                                : "压测独立请求编号-" + idx;
                        long reqStart = System.nanoTime();
                        HttpResponse<String> resp = sendOnce(client, url, isBaseline, noCacheHeader, prompt);
                        long costMs = (System.nanoTime() - reqStart) / 1_000_000;
                        latencies.add(costMs);
                        if (resp.statusCode() == 200) {
                            success.incrementAndGet();
                        }
                        if ("HIT".equalsIgnoreCase(resp.headers().firstValue("X-Aegis-Cache").orElse(""))) {
                            cacheHits.incrementAndGet();
                        }
                    } finally {
                        semaphore.release();
                    }
                    return null;
                }));
            }
            for (Future<Void> f : futures) {
                f.get();
            }
        }
        double totalSec = (System.nanoTime() - suiteStart) / 1_000_000_000.0;

        Collections.sort(latencies);
        double avg = latencies.stream().mapToLong(Long::longValue).average().orElse(0.0);
        long p50 = percentile(latencies, 0.50);
        long p95 = percentile(latencies, 0.95);
        long p99 = percentile(latencies, 0.99);
        double qps = TOTAL_REQUESTS / Math.max(0.001, totalSec);
        double successRate = (success.get() * 100.0) / TOTAL_REQUESTS;
        double cacheRate = (cacheHits.get() * 100.0) / TOTAL_REQUESTS;

        return new BenchResult(name, TOTAL_REQUESTS, successRate, qps, avg, p50, p95, p99, cacheRate);
    }

    private static HttpResponse<String> sendOnce(HttpClient client,
                                                 String url,
                                                 boolean isBaseline,
                                                 boolean noCacheHeader,
                                                 String prompt) throws Exception {
        String body = """
                {"model":"%s","stream":false,"temperature":0.1,"messages":[{"role":"user","content":"%s"}]}
                """.formatted(isBaseline ? "mock-gpt-4o-mini" : "mock-chat", prompt);

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + API_KEY)
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (noCacheHeader) {
            builder.header("X-Aegis-No-Cache", "true");
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static long percentile(List<Long> sorted, double p) {
        if (sorted.isEmpty()) return 0;
        int idx = Math.min(sorted.size() - 1, (int) Math.ceil(p * sorted.size()) - 1);
        return sorted.get(Math.max(0, idx));
    }

    private static void printRow(BenchResult r) {
        System.out.printf("| %s | %d | %.1f%% | %.1f | %.1f ms | %d ms | %d ms | %d ms | %.1f%% |%n",
                r.name, r.total, r.successRate, r.qps, r.avgMs, r.p50Ms, r.p95Ms, r.p99Ms, r.cacheHitRate);
    }

    private record BenchResult(
            String name, int total, double successRate, double qps,
            double avgMs, long p50Ms, long p95Ms, long p99Ms, double cacheHitRate) {
    }
}
