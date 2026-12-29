export interface AccordionItem {
  id: string
  title: string
  detail: string
  /** 1-based 闭区间行号，对应当前页 code 文本的起止行 */
  highlightLines: [number, number]
}

export interface HighlightSlide {
  kind: 'highlight'
  id: string
  eyebrow: string
  title: string
  shortTitle: string
  summary: string
  filePath: string
  language: 'java' | 'lua'
  code: string
  items: AccordionItem[]
}

export interface BenchmarkSlide {
  kind: 'benchmark'
  id: string
  eyebrow: string
  title: string
  shortTitle: string
  summary: string
}

export type ShowcaseSlide = HighlightSlide | BenchmarkSlide

export const SHOWCASE_SLIDES: ShowcaseSlide[] = [
  {
    kind: 'highlight',
    id: 'streaming',
    eyebrow: '01 · REACTIVE STREAMING',
    title: '非阻塞流式透传与断连止损',
    shortTitle: '流式透传与断连止损',
    summary: '全链路基于 Reactor Netty 非阻塞处理长连接 SSE，客户端停止生成时秒级掐断上游连接。',
    filePath: 'gateway-provider/.../OpenAiCompatibleAdapter.java & ResilientLlmOrchestrator.java',
    language: 'java',
    code: `// OpenAiCompatibleAdapter.java — WebClient 非阻塞流式透传
@Override
public Flux<ServerSentEvent<String>> chatCompletionStream(
        ProviderChannelConfig channel, ChatCompletionRequest request) {
    ChatCompletionRequest upstreamReq = buildUpstreamChatRequest(request, channel.getActualModel(), true);
    String url = buildEndpointUrl(channel.getBaseUrl(), "/chat/completions");

    return webClient.post()
            .uri(url)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + channel.getApiKey())
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.TEXT_EVENT_STREAM)
            .bodyValue(upstreamReq)
            .retrieve()
            .onStatus(HttpStatusCode::isError, resp -> resp.bodyToMono(String.class)
                    .defaultIfEmpty("")
                    .flatMap(body -> Mono.error(new GatewayException(
                            resp.statusCode().value(), "UPSTREAM_STREAM_ERROR", body))))
            .bodyToFlux(SSE_TYPE)
            .timeout(Duration.ofMillis(channel.getTimeoutMs()));
}

// ResilientLlmOrchestrator.java — 原子 TTFT 观测 & 断连即时止损
AtomicBoolean firstTokenEmitted = new AtomicBoolean(false);
AtomicLong firstTokenNanos = new AtomicLong(-1L);
AtomicInteger promptTokens = new AtomicInteger(0);
AtomicInteger completionTokens = new AtomicInteger(0);
AtomicInteger totalTokens = new AtomicInteger(0);
StringBuilder replyAccumulator = new StringBuilder();

return adapter.chatCompletionStream(channel, request)
        .transformDeferred(CircuitBreakerOperator.of(cb))
        .doOnNext(event -> {
            if (firstTokenEmitted.compareAndSet(false, true)) {
                firstTokenNanos.set(System.nanoTime());
            }
            inspectStreamChunk(event.data(), promptTokens, completionTokens, totalTokens, replyAccumulator);
        })
        .doOnComplete(() -> {
            long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
            long ttftMs = firstTokenNanos.get() > 0
                    ? (firstTokenNanos.get() - startNanos) / 1_000_000 : -1;
            if (totalTokens.get() > 0) {
                onActualTokens.accept(totalTokens.get());
            }
            BigDecimal cost = AsyncCallEventPublisher.calculateCost(
                    channel, promptTokens.get(), completionTokens.get());
            publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(),
                    channel.getChannelName(), 200, true, ttftMs, totalMs,
                    promptTokens.get(), completionTokens.get(), cost, false, null, Instant.now()));
        })
        .doOnCancel(() -> log.warn(
                "[traceId={}] Client disconnected early; upstream cancelled | channel={}",
                traceId, channel.getChannelName()));`,
    items: [
      {
        id: 'non-blocking',
        title: '全链路零阻塞事件循环',
        detail:
          '传统 Servlet 阻塞线程模型在 5~30s 的大模型流式响应下极易耗尽线程池。网关通过 WebClient bodyToFlux(SSE_TYPE) 直接流式透传，Netty EventLoop 线程全程无同步 IO 阻塞。',
        highlightLines: [8, 20],
      },
      {
        id: 'ttft-atomic',
        title: '原子级首字延迟（TTFT）采集',
        detail:
          '通过 AtomicBoolean.compareAndSet 在首帧到达瞬间锁定 firstTokenNanos，同时无侵入旁路解析每个 SSE Chunk 的 usage 与回复文本，供后续 TPM 校准与语义缓存写入。',
        highlightLines: [24, 38],
      },
      {
        id: 'cancel-stop-loss',
        title: 'doOnCancel() 客户端断连即时止损',
        detail:
          '当用户在前端点击「停止生成」或连接意外中断时，Reactor 自动向下游与上游传导 cancel 信号立即关闭上游 TCP 连接，彻底避免无效 Token 持续扣费。',
        highlightLines: [52, 54],
      },
    ],
  },
  {
    kind: 'highlight',
    id: 'rate-limit',
    eyebrow: '02 · DUAL RATE LIMITING',
    title: 'RPM + TPM 双维限流与动态校准',
    shortTitle: 'RPM/TPM 双维限流',
    summary: '单次大模型请求 Token 消耗差异可达百倍，采用 Redis + Lua 原子预扣与流结束多退少补精准控本。',
    filePath: 'gateway-core/.../lua/rpm_tpm_rate_limit.lua & tpm_reconcile.lua',
    language: 'lua',
    code: `-- rpm_tpm_rate_limit.lua — 单次 RTT 原子校验并预扣 RPM + TPM 双令牌桶
local rpm_key, tpm_key = KEYS[1], KEYS[2]
local rpm_cap = tonumber(ARGV[1])
local tpm_cap = tonumber(ARGV[2])
local req_tokens = tonumber(ARGV[3])
local now_ms = tonumber(ARGV[4])

local function refill(key, cap, rate_per_ms)
    local data = redis.call('HMGET', key, 'tokens', 'ts')
    local tokens, last_ts = tonumber(data[1]), tonumber(data[2])
    if tokens == nil or last_ts == nil then
        return cap
    end
    local delta = math.max(0, now_ms - last_ts)
    return math.min(cap, tokens + delta * rate_per_ms)
end

local cur_rpm = refill(rpm_key, rpm_cap, rpm_cap / 60000.0)
local cur_tpm = refill(tpm_key, tpm_cap, tpm_cap / 60000.0)

if cur_rpm < 1 then
    return {0, 1, math.floor(cur_rpm), math.floor(cur_tpm)} -- RPM_LIMIT_EXCEEDED
end
if cur_tpm < req_tokens then
    return {0, 2, math.floor(cur_rpm), math.floor(cur_tpm)} -- TPM_LIMIT_EXCEEDED
end

redis.call('HMSET', rpm_key, 'tokens', cur_rpm - 1,          'ts', now_ms)
redis.call('PEXPIRE', rpm_key, 120000)
redis.call('HMSET', tpm_key, 'tokens', cur_tpm - req_tokens, 'ts', now_ms)
redis.call('PEXPIRE', tpm_key, 120000)
return {1, 0, math.floor(cur_rpm - 1), math.floor(cur_tpm - req_tokens)}

-- tpm_reconcile.lua — 流结束后异步多退少补校准 (delta = estimated - actual)
local tpm_key = KEYS[1]
local tpm_cap, delta, now_ms = tonumber(ARGV[1]), tonumber(ARGV[2]), tonumber(ARGV[3])
local data = redis.call('HMGET', tpm_key, 'tokens', 'ts')
local tokens, last_ts = tonumber(data[1]), tonumber(data[2])
if tokens == nil or last_ts == nil then
    return tpm_cap
end

local elapsed  = math.max(0, now_ms - last_ts)
local refilled = math.min(tpm_cap, tokens + elapsed * (tpm_cap / 60000.0))
local adjusted = math.max(0, math.min(tpm_cap, refilled + delta))
redis.call('HMSET', tpm_key, 'tokens', adjusted, 'ts', now_ms)
redis.call('PEXPIRE', tpm_key, 120000)
return math.floor(adjusted)

-- DualRateLimiter.java — Redis 500ms 超时保护 + 本地内存桶无感降级
-- redisTemplate.execute(acquireScript, List.of(rpmKey, tpmKey), args)
--     .next()
--     .timeout(Duration.ofMillis(500))
--     .map(this::parseRedisDecision)
--     .onErrorResume(ex -> Mono.fromSupplier(() -> acquireLocal(tenant, estimatedTokens)));`,
    items: [
      {
        id: 'lua-atomic',
        title: '单次 RTT 双令牌桶原子预扣',
        detail:
          '在 Lua 脚本内基于 now_ms 惰性补充 RPM 与 TPM 两个令牌桶，仅当请求数与 jtokkit 预估 Token 同时充足时才一起扣减，杜绝并发竞态与半扣漏放。',
        highlightLines: [8, 32],
      },
      {
        id: 'tpm-reconcile',
        title: '流结束后 TPM 多退少补校准',
        detail:
          '流式输出在请求前无法预知最终 Completion Tokens，先按预估值预扣；响应结束拿到真实 usage 后，由 tpm_reconcile.lua 按 delta = estimated - actual 异步返还或补扣。',
        highlightLines: [34, 48],
      },
      {
        id: 'memory-fallback',
        title: '500ms 超时保护与内存桶自动降级',
        detail:
          'DualRateLimiter 对 Redis 执行加设 500ms 超时保护，当 Redis 抖动或未部署时自动降级至本地 ConcurrentHashMap 双令牌桶，避免限流组件单点拖垮整个网关。',
        highlightLines: [50, 55],
      },
    ],
  },
  {
    kind: 'highlight',
    id: 'failover',
    eyebrow: '03 · FAULT TOLERANCE',
    title: '首字前无感 Failover 与熔断隔离',
    shortTitle: '首字前 Failover 容灾',
    summary: '精准界定流式容灾边界：首字前故障秒切备用厂商，首字后中断严格止损，绝不向客户端拼接乱码。',
    filePath: 'gateway-core/.../router/ResilientLlmOrchestrator.java',
    language: 'java',
    code: `private Flux<ServerSentEvent<String>> tryStreamCandidate(
        String traceId, Long tenantId, ChatCompletionRequest request,
        List<ProviderChannelConfig> candidates, int index,
        IntConsumer onActualTokens, Consumer<String> onReplyCompleted) {
    ProviderChannelConfig channel = candidates.get(index);
    LlmProviderAdapter adapter = providerRegistry.getAdapter(channel.getProviderType());
    CircuitBreaker cb = circuitBreakerRegistry.circuitBreaker("channel-" + channel.getChannelName());
    long startNanos = System.nanoTime();
    AtomicBoolean firstTokenEmitted = new AtomicBoolean(false);

    return adapter.chatCompletionStream(channel, request)
            .transformDeferred(CircuitBreakerOperator.of(cb))
            .doOnNext(event -> {
                if (firstTokenEmitted.compareAndSet(false, true)) {
                    firstTokenNanos.set(System.nanoTime());
                }
                inspectStreamChunk(event.data(), promptTokens, completionTokens, totalTokens, replyAccumulator);
            })
            .onErrorResume(ex -> {
                // 1. 首字前故障（超时 / 429 / 5xx / 熔断跳闸）：无感切至备用通道
                if (!firstTokenEmitted.get()
                        && index + 1 < candidates.size()
                        && isRetryableForFailover(ex)) {
                    log.warn("[traceId={}] Pre-first-token failure on [{}], failing over to [{}]",
                            traceId, channel.getChannelName(), candidates.get(index + 1).getChannelName());
                    return tryStreamCandidate(traceId, tenantId, request,
                            candidates, index + 1, onActualTokens, onReplyCompleted);
                }

                long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
                long ttftMs = firstTokenNanos.get() > 0
                        ? (firstTokenNanos.get() - startNanos) / 1_000_000 : -1;

                // 2. 首字后中途断流：严禁重切模型，下发标准错误帧防止前端拼接乱码
                if (firstTokenEmitted.get()) {
                    publishEvent(new LlmCallEvent(traceId, tenantId, request.getModel(),
                            channel.getChannelName(), 502, true, ttftMs, totalMs,
                            promptTokens.get(), completionTokens.get(), BigDecimal.ZERO,
                            false, "MID_STREAM_ERROR: " + ex.getMessage(), Instant.now()));
                    return Flux.just(ServerSentEvent.<String>builder()
                            .event("error")
                            .data("{\\"error\\":{\\"code\\":\\"MID_STREAM_ERROR\\",\\"message\\":\\"Upstream interrupted mid-stream\\"}}")
                            .build());
                }
                Throwable finalErr = wrapFinalError(ex);
                return Flux.error(finalErr);
            });
}

private boolean isRetryableForFailover(Throwable ex) {
    if (ex instanceof CallNotPermittedException || ex instanceof TimeoutException) {
        return true;
    }
    if (ex instanceof GatewayException ge) {
        int status = ge.getHttpStatus();
        return status == 429 || status >= 500 || status == 408;
    }
    return true;
}`,
    items: [
      {
        id: 'circuit-breaker',
        title: '按通道隔离的响应式熔断器',
        detail:
          '每个上游通道绑定独立的 Resilience4j CircuitBreaker，通过 CircuitBreakerOperator 编排进 Reactor 流。一旦某厂商失败率超过滑动窗口阈值即刻跳闸 OPEN，直接跳过故障节点不再白等超时。',
        highlightLines: [5, 12],
      },
      {
        id: 'pre-first-token',
        title: '首字前无感切换备用通道',
        detail:
          '仅在连接建立或首字尚未吐出（!firstTokenEmitted.get()）时遭遇 429、超时、5xx 或熔断拒绝，才自动递归切换候选列表中的下一个备用通道，终端用户全程无感知。',
        highlightLines: [20, 28],
      },
      {
        id: 'mid-stream-stop',
        title: '首字后中断严格禁止重切',
        detail:
          '若已向客户端吐出前半段内容后上游中途断流，绝不重新切换模型从头生成（防止前端把两段回答拼成乱码），而是精准下发 MID_STREAM_ERROR 事件并记录异常 Trace。',
        highlightLines: [34, 44],
      },
    ],
  },
  {
    kind: 'highlight',
    id: 'semantic-cache',
    eyebrow: '04 · SEMANTIC CACHE',
    title: '语义缓存与毫秒级流式回放',
    shortTitle: '语义缓存与回放',
    summary: '基于向量余弦相似度复用高频相似问答，以四重防误命中规则兜底语义准确性，并模拟 SSE 丝滑吐字。',
    filePath: 'gateway-core/.../cache/SemanticCacheService.java',
    language: 'java',
    code: `public boolean isEligible(ChatCompletionRequest request, boolean routeEnableCache, boolean noCacheHeader) {
    if (!gatewayProperties.getSemanticCache().isEnabled() || !routeEnableCache || noCacheHeader) {
        return false;
    }
    // 规则 1：多轮对话（>2 条消息，即超出 system + 单条 user）跳过语义缓存
    if (request.getMessages().size() > 2) {
        return false;
    }
    // 规则 2：高随机性温度跳过语义缓存
    if (request.getTemperature() != null && request.getTemperature() > 0.3) {
        return false;
    }
    // 规则 3：携带 Tool Calling / Function Calling 定义必须跳过语义缓存
    if (request.hasTools()) {
        return false;
    }
    return extractUserPrompt(request) != null;
}

public Optional<CacheHit> lookup(ChatCompletionRequest request) {
    String prompt = extractUserPrompt(request);
    float[] queryVec = embeddingService.embed(prompt);
    double threshold = gatewayProperties.getSemanticCache().getSimilarityThreshold();
    long nowMs = System.currentTimeMillis();

    CacheEntry best = null;
    double bestScore = -1.0;
    for (CacheEntry entry : entries) {
        if (entry.expireAtMs() < nowMs) {
            entries.remove(entry);
            continue;
        }
        if (!entry.logicalModel().equals(request.getModel())) {
            continue;
        }
        double sim = cosineSimilarity(queryVec, entry.embedding());
        if (sim >= threshold && sim > bestScore) {
            bestScore = sim;
            best = entry;
        }
    }
    return best != null ? Optional.of(new CacheHit(best.replyContent(), bestScore)) : Optional.empty();
}

public Flux<ServerSentEvent<String>> replayAsStream(String model, String cachedReply) {
    String id = "chatcmpl-cache-" + UUID.randomUUID().toString().substring(0, 8);
    List<String> slices = new ArrayList<>();
    for (int i = 0; i < cachedReply.length(); i += 8) {
        slices.add(cachedReply.substring(i, Math.min(cachedReply.length(), i + 8)));
    }

    Flux<ServerSentEvent<String>> dataFlux = Flux.fromIterable(slices)
            .delayElements(Duration.ofMillis(5))
            .map(slice -> ServerSentEvent.<String>builder().data(toJson(chunkOf(id, model, slice))).build());

    return Flux.concat(
            dataFlux,
            Flux.just(
                    ServerSentEvent.<String>builder().data(toJson(endChunkWithZeroUsage(id, model))).build(),
                    ServerSentEvent.<String>builder().data(GatewayConstants.SSE_DONE).build()
            )
    );
}`,
    items: [
      {
        id: 'cache-guard',
        title: '四重防误命中准入规则',
        detail:
          '并非所有请求都适合缓存。系统严格跳过多轮对话（强上下文依赖）、高随机性采样（temperature > 0.3）、携带 Tool Calling 定义的 Agent 请求，以及显式声明 X-Aegis-No-Cache: true 的调用。',
        highlightLines: [1, 18],
      },
      {
        id: 'vector-lookup',
        title: '按逻辑模型隔离的向量相似度检索',
        detail:
          '将用户提问转为向量后，仅在同一 logicalModel 维度与未过期条目间计算余弦相似度，达到阈值即命中，避免不同能力定位的模型互相串答。',
        highlightLines: [20, 43],
      },
      {
        id: 'sse-replay',
        title: '零配额消耗的 SSE 模拟回放',
        detail:
          '语义缓存位于限流层之前，命中后将缓存文本按 8 字符切片并以 5ms 节奏模拟 SSE 流式吐出，既兼容 OpenAI 流式客户端体验，又实现 < 10ms TTFT 与 0 Token 费用。',
        highlightLines: [45, 63],
      },
    ],
  },
  {
    kind: 'highlight',
    id: 'pii-guardrail',
    eyebrow: '05 · STREAMING GUARDRAIL',
    title: '跨 Chunk 滑动窗口流式 PII 脱敏',
    shortTitle: '流式滑动窗口脱敏',
    summary: '解决手机号、身份证、API Key 在流式吐字时被拆散到多个 SSE Chunk 导致逐块正则 100% 漏检的难题。',
    filePath: 'gateway-core/.../guardrail/StreamingPiiRedactor.java',
    language: 'java',
    code: `public Flux<ServerSentEvent<String>> apply(Flux<ServerSentEvent<String>> upstream) {
    return upstream.concatMapIterable(this::processEvent);
}

private List<ServerSentEvent<String>> processEvent(ServerSentEvent<String> event) {
    String data = event.data();
    if (data == null || data.isBlank()) return List.of(event);

    // 结束标志：先全量 flush 尾部缓冲再转发 [DONE]
    if (GatewayConstants.SSE_DONE.equals(data.trim())) {
        List<ServerSentEvent<String>> out = new ArrayList<>();
        flushRemainingInto(out);
        out.add(event);
        return out;
    }

    ObjectNode objNode = (ObjectNode) objectMapper.readTree(data);
    JsonNode firstChoice = objNode.path("choices").get(0);
    JsonNode contentNode = firstChoice.path("delta").path("content");
    String finishReason = firstChoice.path("finish_reason").asText(null);

    if (contentNode.isTextual()) {
        lastTemplateChunk.set(objNode.deepCopy());
        buffer.append(contentNode.asText());

        // 仅对右边界已封口的完整命中执行脱敏，未决尾部冻结在 buffer 内等待后续 Chunk
        GuardrailService.SettledRedactionResult settled =
                guardrailService.redactSettledPii(buffer.toString());
        buffer.setLength(0);
        buffer.append(settled.text());

        int windowLimit = buffer.length() - windowSize;
        int emitLen = Math.min(windowLimit, settled.holdIndex());

        // O(1) 内存上界兜底：超长无分隔符文本超过 maxHoldSize 时强制推进并做兜底脱敏
        if (buffer.length() - Math.max(0, emitLen) > maxHoldSize) {
            String forced = guardrailService.redactPii(buffer.toString());
            buffer.setLength(0);
            buffer.append(forced);
            emitLen = Math.max(0, buffer.length() - windowSize);
        }

        if (finishReason != null && !finishReason.isEmpty()) {
            List<ServerSentEvent<String>> out = new ArrayList<>();
            flushRemainingInto(out);
            return out;
        }
        if (emitLen <= 0) return List.of();

        String safePrefix = buffer.substring(0, emitLen);
        buffer.delete(0, emitLen);
        return List.of(buildChunkEvent(objNode, safePrefix));
    }
    return List.of(event);
}

private void flushRemainingInto(List<ServerSentEvent<String>> out) {
    if (buffer.isEmpty()) return;
    String finalSafe = guardrailService.redactPii(buffer.toString());
    buffer.setLength(0);
    ObjectNode template = lastTemplateChunk.get();
    if (template != null && !finalSafe.isEmpty()) {
        ObjectNode copy = template.deepCopy();
        ((ObjectNode) copy.path("choices").get(0)).remove("finish_reason");
        out.add(buildChunkEvent(copy, finalSafe));
    }
}`,
    items: [
      {
        id: 'right-boundary-settling',
        title: '滑动窗口 + 右边界封口（Settling）',
        detail:
          '上游流式输出常将 11 位手机号拆成 "138"、"1234"、"5678" 三个独立 Chunk。脱敏器维护固定尾部缓冲窗口，只对右边界已封口的完整敏感词执行脱敏，未决尾部留在 buffer 等待下一帧，并以单遍非重叠规则（API_KEY > EMAIL > ID_CARD > PHONE）避免前缀截断误伤。',
        highlightLines: [22, 33],
      },
      {
        id: 'bounded-memory',
        title: 'O(1) 内存上界防 DoS 兜底',
        detail:
          '遇到极端超长连续无分隔符文本（如恶意吐出大段 Base64 导致右边界迟迟不封口）时，挂起缓冲超过 maxHoldSize 即强制执行兜底脱敏并推进发射指针，确保单连接内存严格有界。',
        highlightLines: [35, 41],
      },
      {
        id: 'tail-flush',
        title: '尾帧与 [DONE] 强制全量 Flush',
        detail:
          '监听到 finish_reason 或 [DONE] 帧时，立即调用 flushRemainingInto 对缓冲区残余尾部做终态全量 redactPii 脱敏并补发最后一段内容，保证数据零丢失、敏感词零逃逸。',
        highlightLines: [57, 67],
      },
    ],
  },
  {
    kind: 'highlight',
    id: 'observability',
    eyebrow: '06 · ASYNC OBSERVABILITY',
    title: '主链路零阻塞可观测与批量落盘',
    shortTitle: '异步可观测与落盘',
    summary: '调用审计、实时大盘广播与数据库持久化彻底脱离请求主线程，以无反压热流和攒批写入兼顾实时性与高吞吐。',
    filePath: 'gateway-core/.../AsyncCallEventPublisher.java & CallLogBatchWriter.java',
    language: 'java',
    code: `// AsyncCallEventPublisher.java — 无反压热流广播 + 异步持久化分发
private final Sinks.Many<LlmCallEvent> liveSink =
        Sinks.many().multicast().directBestEffort();

public void publish(LlmCallEvent event) {
    if (event == null) return;
    asyncExecutor.submit(() -> {
        try {
            metricsStore.record(event);     // 10s 环形分桶 + 直方图 P50/P95
            liveSink.tryEmitNext(event);    // 推给 /admin/events/stream，慢订阅者直接丢弃
            forwardForPersistence(event);
        } catch (Exception ex) {
            log.warn("Failed to record observability event: {}", ex.getMessage());
        }
    });
}

private void forwardForPersistence(LlmCallEvent event) {
    if (gatewayProperties == null) return;
    if (gatewayProperties.getObservability().isKafkaEnabled() && kafkaProducer != null) {
        kafkaProducer.send(event);          // 生产高并发：投递 Kafka 异步削峰
    } else if (gatewayProperties.getPersistence().isEnabled() && batchWriter != null) {
        batchWriter.enqueue(event);         // 轻量部署：直入 R2DBC 无锁批写队列
    }
}

// CallLogBatchWriter.java — 无锁攒批 + 定时 + 优雅停机刷盘
public void enqueue(LlmCallEvent event) {
    if (event == null || repository == null) return;
    if (queuedCount.get() >= MAX_QUEUE_SIZE) {
        log.warn("Queue full ({}), dropping traceId={}", MAX_QUEUE_SIZE, event.traceId());
        return;
    }
    queue.offer(event);
    if (queuedCount.incrementAndGet() >= DEFAULT_BATCH_SIZE) {
        flushBatch();
    }
}

public void flushBatch() {
    if (repository == null || queue.isEmpty()) return;
    List<LlmCallLogEntity> batch = new ArrayList<>(DEFAULT_BATCH_SIZE);
    for (int i = 0; i < 50; i++) {
        LlmCallEvent event = queue.poll();
        if (event == null) break;
        queuedCount.decrementAndGet();
        batch.add(toEntity(event));
    }
    if (!batch.isEmpty()) {
        repository.saveAll(batch).collectList().subscribe(
                saved -> log.debug("Persisted {} rows to llm_call_log", saved.size()),
                ex -> log.warn("Failed to persist batch: {}", ex.getMessage()));
    }
}

@PreDestroy
public void shutdown() {
    flushBatch();
    scheduler.shutdown();
}`,
    items: [
      {
        id: 'best-effort-sink',
        title: 'directBestEffort 无反压热流广播',
        detail:
          '所有调用事件（含 400/401/403/429 本地拦截事件）异步提交至独立单线程 worker，经 directBestEffort Sink 推送给 /admin/events/stream。无人观看时零开销丢弃，慢浏览器绝不反压主链路。',
        highlightLines: [2, 16],
      },
      {
        id: 'dual-persistence',
        title: 'Kafka 削峰与 R2DBC 直落双轨解耦',
        detail:
          '高并发生产环境开启 Kafka 将日志异步削峰再消费入库；轻量部署或本地演示时直接投递 R2DBC 批量写入器，启动时还可由 ObservabilityHydrationService 从 MySQL 回填历史统计。',
        highlightLines: [18, 25],
      },
      {
        id: 'batch-flush',
        title: '满批 + 定时 + 优雅停机刷盘',
        detail:
          'CallLogBatchWriter 通过无锁队列缓冲日志，满足 20 条或每 2 秒触发一次 R2DBC saveAll 批量写入，大幅压低 MySQL IOPS；设置 10,000 队列上限防 OOM，并在 @PreDestroy 停机前刷空残余数据。',
        highlightLines: [28, 60],
      },
    ],
  },
  {
    kind: 'benchmark',
    id: 'benchmark',
    eyebrow: '07 · BENCHMARK & IMPACT',
    title: '量化性能压测与真实收益',
    shortTitle: '基准压测数据',
    summary: 'Mock LLM 吞吐基准压测（每组 200 请求 · 成功率 100%）与真实上游 6 题语义缓存准确率、成本及反例边界实测。',
  },
]

export const THROUGHPUT_BENCHMARK = [
  { name: '直连 Mock LLM', short: '直连 Mock LLM', qps: 293.3, fill: '#3f4552' },
  { name: '经网关，绕过语义缓存', short: '网关 · 绕过缓存', qps: 255.3, fill: '#8e98ab' },
  { name: '经网关，命中预热语义缓存', short: '网关 · 命中缓存', qps: 4476.1, fill: '#f8f9fc' },
]

export const LATENCY_BENCHMARK = [
  { metric: 'Avg', baseline: 135.3, noCache: 149.5, cache: 7.8 },
  { metric: 'P50', baseline: 136, noCache: 148, cache: 6 },
  { metric: 'P95', baseline: 145, noCache: 172, cache: 20 },
  { metric: 'P99', baseline: 151, noCache: 180, cache: 28 },
]

export interface SemanticCacheEvalRow {
  scenario: string
  hit: string
  correct: string
  ttftP50: string
  totalP50: string
  tokens: string
  cost: string
  tone: 'neutral' | 'positive' | 'danger' | 'recovery'
}

export const SEMANTIC_CACHE_EVAL: SemanticCacheEvalRow[] = [
  {
    scenario: '同义改写，绕过缓存',
    hit: '0/6',
    correct: '6/6',
    ttftP50: '1,341.5 ms',
    totalP50: '1,342.5 ms',
    tokens: '933',
    cost: '$0.000882',
    tone: 'neutral',
  },
  {
    scenario: '原题首次请求，预热缓存',
    hit: '0/6',
    correct: '6/6',
    ttftP50: '1,409.5 ms',
    totalP50: '1,411.5 ms',
    tokens: '898',
    cost: '$0.000817',
    tone: 'neutral',
  },
  {
    scenario: '原题重放',
    hit: '6/6',
    correct: '6/6',
    ttftP50: '12 ms',
    totalP50: '12 ms',
    tokens: '0',
    cost: '$0',
    tone: 'positive',
  },
  {
    scenario: '同义改写，允许缓存',
    hit: '3/6',
    correct: '6/6',
    ttftP50: '722.5 ms',
    totalP50: '724 ms',
    tokens: '477',
    cost: '$0.000469',
    tone: 'positive',
  },
  {
    scenario: '相似问法，正确答案已变',
    hit: '6/6',
    correct: '0/6',
    ttftP50: '13.5 ms',
    totalP50: '14.5 ms',
    tokens: '0',
    cost: '$0',
    tone: 'danger',
  },
  {
    scenario: '同一批反例，绕过缓存',
    hit: '0/6',
    correct: '6/6',
    ttftP50: '1,422.5 ms',
    totalP50: '1,425 ms',
    tokens: '1,046',
    cost: '$0.001108',
    tone: 'recovery',
  },
]
