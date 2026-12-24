<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/logo-dark.svg" />
  <source media="(prefers-color-scheme: light)" srcset="docs/assets/logo-light.svg" />
  <img src="docs/assets/logo-light.svg" width="72" height="72" alt="Aegis LLM Gateway Owl Logo" />
</picture>

# Aegis LLM Gateway

**面向高并发 SSE 流式场景的企业级多模型 AI 网关与实时可观测治理平台**

统一 OpenAI 兼容协议代理 · `Redis + Lua` RPM/TPM 双维限流 · 首字前无感 Failover 容灾<br/>
跨 Chunk 滑动窗口 PII 脱敏 · 向量语义缓存流式回放 · 10s 环形分桶实时可观测控制台

<p>
  <img src="https://img.shields.io/badge/Java-21_LTS-ED8B00?style=flat-square&logo=openjdk&logoColor=white" alt="Java 21" />
  <img src="https://img.shields.io/badge/Spring_Boot-3.4.3-6DB33F?style=flat-square&logo=springboot&logoColor=white" alt="Spring Boot 3.4" />
  <img src="https://img.shields.io/badge/WebFlux-Reactor_Netty-6DB33F?style=flat-square" alt="Spring WebFlux" />
  <img src="https://img.shields.io/badge/Redis-Lua_Token_Bucket-DC382D?style=flat-square&logo=redis&logoColor=white" alt="Redis Lua" />
  <img src="https://img.shields.io/badge/Resilience4j-CircuitBreaker-2563EB?style=flat-square" alt="Resilience4j" />
  <img src="https://img.shields.io/badge/Console-React_18_%2B_Tailwind-38BDF8?style=flat-square&logo=react&logoColor=white" alt="React Console" />
</p>

<p>
  <a href="https://longwebling.github.io/aegis-llm-gateway/">
    <img src="https://img.shields.io/badge/Live_Showcase-%E2%96%B6_%E5%9C%A8%E7%BA%BF%E4%BA%A4%E4%BA%92%E5%BC%8F%E4%BD%93%E9%AA%8C_%E2%86%97-2563EB?style=for-the-badge&logo=githubpages&logoColor=white&labelColor=1E293B" alt="▶ 在线交互式体验 · Live Showcase" />
  </a>
</p>

<p>
  <a href="#-视觉预览">视觉预览</a> •
  <a href="#-3-行代码无缝接入">无缝接入</a> •
  <a href="#-系统架构与治理链路">核心架构</a> •
  <a href="#-硬核工程设计深度剖析">工程设计</a> •
  <a href="#-性能压测与真实收益">压测数据</a> •
  <a href="#-快速启动">快速启动</a>
</p>

</div>

<!-- [GITHUB_NATIVE_VIDEO_SLOT] 录制好 MP4 演示视频后，拖入 GitHub Issue 编辑框生成 https://github.com/user-attachments/assets/... 链接，独占一行粘贴在此注释下方（上下各留空行）即可在首屏渲染 GitHub 原生高清视频播放器。分镜脚本见 docs/VIDEO_RECORDING_GUIDE.md -->

<p align="center">
  <a href="https://longwebling.github.io/aegis-llm-gateway/">
    <img src="docs/assets/hero-showcase-benchmark.png" width="100%" alt="Aegis LLM Gateway Showcase Benchmark Impact" />
  </a>
</p>

<p align="center">
  <sub>▲ <b>交互式亮点演示模式（<a href="https://longwebling.github.io/aegis-llm-gateway/">点击上方按钮或图片立即免部署体验 ↗</a> · 本地 <code>/showcase</code>，按 <code>F</code> 进系统真全屏）</b>：7 页核心架构代码联动高亮 + 压测量化收益对比</sub>
</p>

---

## ✨ 为什么需要 Aegis LLM Gateway？

传统微服务网关（如 Nginx、常规 Spring Cloud Gateway）面向**短连接、固定报文与 QPS 限流**设计，直接代理大模型流量时会遭遇 4 个典型生产痛点：

| 传统网关痛点 | Aegis LLM Gateway 工程解法 |
| :--- | :--- |
| **SSE 长连接耗尽阻塞线程池**：单次大模型流式响应持续 5~30s，Servlet 阻塞模型并发受限 | 全链路基于 **Spring WebFlux (Reactor Netty)** 非阻塞透传，监听 `doOnCancel()` 客户端断连即刻掐断上游止损 |
| **QPS 限流管不住 Token 成本**：单次调用消耗 50 与 10,000 Token 成本相差 200 倍 | 基于 `jtokkit` 本地分词与 **Redis + Lua** 实现租户级 **RPM + TPM 双令牌桶**（请求前预扣 + 流结束后异步多退少补） |
| **多厂商接口割裂且频繁 429/超时**：单点模型限流或抖动直接导致业务报错 | Adapter 模式屏蔽 DeepSeek / Qwen / OpenAI 差异；结合 **Resilience4j** 实现权重/成本动态路由与**首字前无感 Failover** |
| **PII 隐私外泄与重复提问烧钱**：敏感信息跨 SSE 分块漏检，高频相似问题反复计费 | 输入 Prompt 注入拦截 + **输出 24 字符滑动窗口跨 Chunk 脱敏**；内置带防误命中红线的**语义缓存**与模拟 SSE 流式回放 |

---

## 🖥️ 视觉预览

控制台采用 **DeepMind 编辑风交互式演示 + Linear Bento 极简暗黑运维控制台**双模式设计，支持免部署在线浏览核心源码亮点，以及本地实时链路拓扑追踪、延迟监控、流式攻防测试与调用审计：

<p align="center">
  <a href="https://longwebling.github.io/aegis-llm-gateway/">
    <img src="docs/assets/showcase-code-split.png" alt="交互式亮点演示模式：单开手风琴联动无边框源码高亮" width="100%" />
  </a>
</p>

<p align="center">
  <sub>✨ <b>交互式亮点演示模式（<code>/showcase</code> · 支持 GitHub Pages 免部署在线访问）</b>：奇偶交替双栏布局、单开手风琴自动定位并高亮对应 Java / Lua 源码行、780ms 电影级推拉横滑与原生系统真全屏</sub>
</p>

<table>
  <tr>
    <td width="50%" valign="top">
      <img src="docs/assets/bento-overview.png" alt="Linear Bento 总览与实时链路拓扑" width="100%" />
      <h4>📊 Bento 总览与 10s 环形分桶时序大盘</h4>
      <p>实时展示请求吞吐面积图、P50 / P95 / TTFT 延迟分位曲线、各治理层本地拦截占比环形图，以及由 SSE 驱动的实时请求光点拓扑。</p>
    </td>
    <td width="50%" valign="top">
      <img src="docs/assets/bento-playground.png" alt="在线流式 Playground 与安全护栏回放" width="100%" />
      <h4>🛡️ 在线流式 Playground 与单次治理轨迹</h4>
      <p>内置正常对话、手机号/密钥脱敏、Prompt 注入拦截与语义缓存命中预设，右侧实时回放该笔请求穿过 7 层治理节点的耗时与计费明细。</p>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <img src="docs/assets/bento-channels.png" alt="多厂商通道健康度与 Resilience4j 熔断拓扑" width="100%" />
      <h4>🔀 多厂商通道池与 Resilience4j 熔断拓扑</h4>
      <p>实时监控 DeepSeek（Flash / V4-Pro）/ Mock 等多厂商通道的熔断器状态（<code>CLOSED</code> / <code>OPEN</code> / <code>HALF_OPEN</code>）、失败率、千 Token 单价及主备 Failover 链路。</p>
    </td>
    <td width="50%" valign="top">
      <img src="docs/assets/bento-audit.png" alt="SSE 实时调用审计与原始事件抽屉" width="100%" />
      <h4>📜 SSE 实时滚动审计流与详情抽屉</h4>
      <p>支持按治理阶段（Stage）、HTTP 状态码与 TraceId 实时过滤，点击任意记录展开侧边抽屉审阅完整 Token 明细与原始 JSON 载荷。</p>
    </td>
  </tr>
</table>

---

## ⚡ 3 行代码无缝接入

网关对外 100% 兼容 OpenAI `/v1/chat/completions`（含 **Tool Calling `tools`/`tool_calls`** 与 **DeepSeek R1 `reasoning_content`** 透传）及 `/v1/embeddings` 标准协议。任何现有业务代码、Agent 框架（Spring AI / LangChain / Cursor / ChatBox）**仅需替换 `base_url` 与平台签发的 `api_key`**，即可透明获得限流、容灾、脱敏、语义缓存与成本可观测能力：

```python
from openai import OpenAI

client = OpenAI(
    base_url="http://localhost:8080/v1",
    api_key="sk-aegis-dev-123456",  # 平台租户专属凭证，彻底屏蔽上游真实厂商密钥
)

stream = client.chat.completions.create(
    model="reasoning-pro",          # 逻辑模型别名：后台动态路由至 DeepSeek V4-Pro / Flash 主备池
    messages=[{"role": "user", "content": "用三句话解释为什么 AI 网关适合使用响应式架构"}],
    stream=True,
)
for chunk in stream:
    print(chunk.choices[0].delta.content or "", end="", flush=True)
```

---

## 🏗️ 系统架构与治理链路

每一笔请求进入网关后，依次穿过 **7 阶全响应式（Non-blocking）治理流水线**，并通过独立异步线程与无反压热流完成指标聚合与大盘广播：

```mermaid
flowchart LR
    Client["客户端<br/>OpenAI SDK / Agent"] --> Auth["1. 凭证鉴权<br/>ApiKeyAuthWebFilter"]
    Auth --> ACL["2. 租户模型 ACL<br/>细粒度模型权限校验"]
    ACL --> GuardIn["3. 输入安全护栏<br/>Prompt 注入拦截 & PII 脱敏"]
    GuardIn --> Cache{"4. 语义缓存<br/>单轮 & 低温度?"}

    Cache -- "HIT (相似度达标)" --> Replay["模拟 SSE 流式回放<br/>毫秒级 TTFT / 0 Token 成本"]
    Cache -- "MISS / 跳过" --> Limit["5. 双维度令牌桶<br/>Redis + Lua (RPM + 预扣 TPM)"]

    Limit --> Router["6. 动态路由与熔断<br/>WEIGHT / COST / LATENCY + 首字前 Failover"]
    Router --> Stream["7. WebClient 流式透传<br/>24 字符滑动窗口脱敏 & doOnCancel 止损"]

    Stream --> Upstream[("上游模型池<br/>DeepSeek / Qwen / OpenAI / Mock")]

    Replay -. "异步零阻塞上报" .-> Bus["AsyncCallEventPublisher<br/>TPM 多退少补校准 / 缓存回填"]
    Stream -. "异步零阻塞上报" .-> Bus
    Bus --> Store["TimeSeriesBuckets (10s 环形分桶)<br/>+ directBestEffort SSE 实时广播"]
```

---

## 🔬 硬核工程设计深度剖析

点击下方折叠面板查看各项核心机制的工程权衡（Trade-offs）与对应源码实现：

<details open>
<summary><b>1. 流式场景下的 RPM + TPM 双维度限流：「预估预扣 + 结束多退少补」</b></summary>
<br/>

- **工程痛点**：流式请求刚到达网关时，无法预知上游大模型最终会生成多少 Completion Tokens。
- **实现方案**：
  1. **请求前原子预扣**：通过 [`TokenEstimator.java`](gateway-core/src/main/java/com/aegis/gateway/core/ratelimit/TokenEstimator.java)（基于 `jtokkit` `cl100k_base`）本地毫秒级计算 `Prompt Tokens + 预估输出上限`，由 [`rpm_tpm_rate_limit.lua`](gateway-core/src/main/resources/lua/rpm_tpm_rate_limit.lua) 按时间戳差值惰性补充令牌并一次性原子校验/扣减 RPM 与 TPM。
  2. **流结束后异步校准**：从 SSE 尾帧 `usage.total_tokens` 提取真实消耗，通过 [`tpm_reconcile.lua`](gateway-core/src/main/resources/lua/tpm_reconcile.lua) 异步归还多扣额度或补扣差额。
  3. **高可用降级**：[`DualRateLimiter.java`](gateway-core/src/main/java/com/aegis/gateway/core/ratelimit/DualRateLimiter.java) 内置 `500ms` 超时保护，当 Redis 不可达时自动降级至本地 `ConcurrentHashMap` 内存双令牌桶，避免限流组件单点拖垮网关。

</details>

<details>
<summary><b>2. 动态路由与严格界定的「首字前 Failover vs 首字后隔离」容灾边界</b></summary>
<br/>

- **工程痛点**：流式生成中途若上游网络抖动断流，若盲目切换备用模型重新生成，会导致客户端已渲染的前半段文字与新模型吐出的文本严重错位拼接。
- **实现方案**（[`DynamicRouter.java`](gateway-core/src/main/java/com/aegis/gateway/core/router/DynamicRouter.java) & [`ResilientLlmOrchestrator.java`](gateway-core/src/main/java/com/aegis/gateway/core/router/ResilientLlmOrchestrator.java)）：
  - 支持 `WEIGHT`（加权随机负载均衡）、`COST`（按输入+输出千 Token 单价自动选最经济主通道）与 `LATENCY`（结合实时通道平均延迟动态选路，冷启动通道自动探针）三种路由策略，并为每个通道绑定独立 Resilience4j `CircuitBreaker`。
  - 通过 `AtomicBoolean firstTokenEmitted` 严守状态边界：**仅在建连阶段或首字（TTFT）吐出前**遇到超时、429、5xx 或熔断器打开时，无感 Failover 至备用通道；**一旦首字已发出**，中途异常绝不重头切流，而是优雅下发标准 `MID_STREAM_ERROR` 事件并记录异常审计。

</details>

<details>
<summary><b>3. 跨 SSE Chunk 敏感信息滑动窗口脱敏与「整词元右边界封口」状态机</b></summary>
<br/>

- **工程痛点**：
  1. **跨块截断漏检**：上游流式吐字时，11 位手机号 `13812345678` 常被拆分为 `"138"`、`"1234"`、`"5678"` 多个独立 SSE Chunk，逐块正则匹配 100% 漏检。
  2. **前缀重叠与复合容器嵌套漏洞**：河北/山西/内蒙古（`13/14/15` 开头）的 18 位身份证在前 11 位抵达右边界时易被误判为手机号导致后 7 位明文泄露；若密钥（如 `sk-abc13812345678xyz`）或邮箱（如 `13812345678@163.com`）内部嵌套手机/身份证子串，串行替换或子词元提前封口会直接破坏密钥/邮箱结构引发明文泄露。
- **实现方案**（[`GuardrailService.java`](gateway-core/src/main/java/com/aegis/gateway/core/guardrail/GuardrailService.java) & [`StreamingPiiRedactor.java`](gateway-core/src/main/java/com/aegis/gateway/core/guardrail/StreamingPiiRedactor.java)）：
  - **复合容器优先的单遍非重叠扫描**：静态全量与流式共用同一套区间扫描器，严格遵循 `API_KEY > EMAIL > ID_CARD > PHONE` 优先级，彻底消除规则间串行破坏。
  - **整词元（Whole-Token）右边界封口判定**：流进行中仅当匹配末尾之后已出现非 ASCII 词元分隔符（空格、标点、中文、换行等）时才原地替换；像 `"13010219990"`、`"13812345678@"`、`"user.13812345678.dev"` 这类右边界尚未封口的连续词元一律冻结等待，直至分隔符到来或 `[DONE]` 统一 flush。
  - **恒定内存上界保护**：结合 24 字符基础滑动窗口与 `stream-max-hold-size: 128` 最大滞留上限，确保极端无分隔符长文本下内存占用严格 `O(1)`。

</details>

<details>
<summary><b>4. 语义缓存（Semantic Cache）：3 条防误命中红线与模拟 SSE 回放</b></summary>
<br/>

- **实现方案**（[`SemanticCacheService.java`](gateway-core/src/main/java/com/aegis/gateway/core/cache/SemanticCacheService.java) & [`LocalHashEmbeddingService.java`](gateway-core/src/main/java/com/aegis/gateway/core/cache/LocalHashEmbeddingService.java)）：
  - 抽象 [`EmbeddingService.java`](gateway-core/src/main/java/com/aegis/gateway/core/cache/EmbeddingService.java) 接口，默认提供零外部依赖的 1/2/3-gram 特征哈希 + L2 归一化向量检索（生产可无缝替换为 BGE-M3 / OpenAI Embeddings + Redis Stack HNSW 索引）。
  - **严格防误命中红线**：多轮上下文对话（`messages.size() > 2`）、高随机性采样（`temperature > 0.3`）、携带 Tool Calling 工具定义（`tools` 非空）或显式声明 `X-Aegis-No-Cache: true` 的请求一律跳过缓存，杜绝答非所问。
  - **协议透明回放**：流式请求命中缓存时自动切片模拟标准 OpenAI SSE 帧序列与 `[DONE]` 尾帧，并在响应头标注 `X-Aegis-Cache: HIT`。

</details>

<details>
<summary><b>5. O(1) 环形时间分桶直方图与无反压实时事件热流</b></summary>
<br/>

- **恒定内存分位数统计**（[`TimeSeriesBuckets.java`](gateway-observability/src/main/java/com/aegis/gateway/observability/store/TimeSeriesBuckets.java)）：采用 `10s × 360` 环形数组（覆盖最近 1 小时）搭配 13 档固定边界延迟直方图，以 **O(1) 写入开销**计算任意时间窗口的 RPS、平均 TTFT 及近似 **P50 / P95 延迟**，无需保留全量历史样本。
- **监控慢消费者隔离**（[`AsyncCallEventPublisher.java`](gateway-core/src/main/java/com/aegis/gateway/core/observability/AsyncCallEventPublisher.java)）：采用 `Sinks.many().multicast().directBestEffort()` 向 `/admin/events/stream` 广播实时调用事件——无控制台订阅时直接丢弃、前端网络卡顿时绝不积压内存或反压网关核心转发链路。

</details>

<details>
<summary><b>6. MySQL 8 R2DBC 响应式持久化、动态热刷新与 Kafka 异步批量落盘</b></summary>
<br/>

完整建表脚本与索引定义见 [`deploy/sql/init.sql`](deploy/sql/init.sql)，全链路采用 **Spring Data R2DBC（`r2dbc-mysql`）** 非阻塞读写，严禁阻塞 Netty EventLoop：
- **5 张治理表全落地**：`tenant`、`api_key`（仅存 SHA-256 哈希）、`model_channel`、`route_rule`、`llm_call_log`。
- **在线动态管理与热刷新**：[`AdminManagementController.java`](gateway-admin/src/main/java/com/aegis/gateway/admin/controller/AdminManagementController.java) 提供 `/admin/manage/{tenants,api-keys,channels,routes,logs}` 完整 CRUD，任何配置变更后自动通过 [`DynamicConfigSyncService.java`](gateway-core/src/main/java/com/aegis/gateway/core/config/DynamicConfigSyncService.java) 热更新网关内存路由与凭证快照，无需重启。
- **Kafka 削峰与批量入库**：[`CallLogBatchWriter.java`](gateway-observability/src/main/java/com/aegis/gateway/observability/sink/CallLogBatchWriter.java) 支持每 20 条或 2 秒定时批量 `saveAll` 写入 `llm_call_log`；开启 `KAFKA_ENABLED=true` 时自动切换经 [`KafkaCallLogProducer.java`](gateway-observability/src/main/java/com/aegis/gateway/observability/kafka/KafkaCallLogProducer.java) 与 [`KafkaCallLogConsumer.java`](gateway-observability/src/main/java/com/aegis/gateway/observability/kafka/KafkaCallLogConsumer.java) 异步削峰消费落盘。

</details>

---

## 📈 性能压测与真实收益

### 1. 网关吞吐与额外开销基准压测

使用仓库内置的 JDK 21 虚拟线程压测工具 [`benchmark/AegisLoadTest.java`](benchmark/AegisLoadTest.java)（测试环境：Windows 11 / JDK 23（编译目标 21）/ 40 并发虚拟线程 / 每组 200 请求 / 上游 Mock LLM 配置固定 `TTFT = 120ms`，JIT 预热后实测）：

| 压测场景 | 请求总数 | 成功率 | 吞吐量 (QPS) | Avg 延迟 | P50 延迟 | P95 延迟 | P99 延迟 | 缓存命中率 |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **1. 直连上游 Mock LLM（基线）** | 200 | 100.0% | 181.4 | 205.1 ms | 138 ms | 514 ms | 517 ms | 0.0% |
| **2. 经 Aegis 网关（全治理链路开启，禁缓存）** | 200 | 100.0% | **239.7** | **155.5 ms** | **151 ms** | **204 ms** | **230 ms** | 0.0% |
| **3. 经 Aegis 网关（开启语义缓存）** | 200 | 100.0% | **1532.9** | **24.0 ms** | **21 ms** | **54 ms** | **75 ms** | **100.0%** |

- **极低治理开销**：在完整开启鉴权、ACL、输入/输出安全护栏、双维限流、动态路由与异步审计的情况下，P50 仅比直连增加约 **13 ms**；且得益于 Reactor Netty `WebClient` 连接池复用，高并发长尾延迟（P95 `204 ms` vs 直连 `514 ms`）反而更加平稳。
- **高频问答加速**：命中语义缓存后吞吐量提升 **6.4 倍**（达 **1532.9 QPS**），P50 响应延迟降至 **21 ms**。

### 2. 接入真实 DeepSeek (`deepseek-v4-pro`) 流式实测

在生产配置下对接 `https://api.deepseek.com/v1` 进行 SSE 长文本流式生成实测：

| 调用轮次 | 路由模型 → 实际通道 | 首字延迟 (TTFT) | 总耗时 | 消耗 Tokens | 上游 Token 成本 |
| :--- | :--- | :---: | :---: | :---: | :---: |
| **首次长文本流式请求（Cache MISS）** | `reasoning-pro` → `deepseek-pro-primary` | `294 ms` | `11,847 ms` | `1,451` | 按实计费 + TPM 校准 |
| **相似问法再次请求（Cache HIT）** | `reasoning-pro` → `semantic-cache` | **`< 10 ms`** | **`< 50 ms`（流式回放）** | **`0`** | **节省 100%** |

> 一键复现压测：`java benchmark/AegisLoadTest.java`（标准 k6 脚本与动态故障注入说明见 [`benchmark/README.md`](benchmark/README.md)）。

---

## 🚀 快速启动

### 1. 本地零外部依赖启动（开箱即跑，无需真实 API Key）

> 环境要求：**JDK 21+**、**Maven 3.9+**、**Node.js 20+**（未启动 Docker Redis 时限流器会自动优雅降级至内存双令牌桶）。

```bash
# 终端 1：启动本地 Mock 大模型服务（端口 8089，支持模拟 TTFT、流式吐字与动态故障率）
mvn -pl gateway-mock-llm -am spring-boot:run

# 终端 2：启动 Aegis 核心网关（端口 8080；如需接入真实模型，在环境变量设置 DEEPSEEK_API_KEY）
mvn -pl gateway-core -am spring-boot:run

# 终端 3：启动可观测治理控制台（端口 5173，自动反代 /v1 与 /admin 至 8080）
cd gateway-dashboard
npm install
npm run dev
```

打开浏览器访问 **`http://localhost:5173`**（按 **`F`** 键可一键切入全屏亮点演示模式 `/showcase`）。

### 2. Docker Compose 基础设施与容器化编排

```bash
cd deploy
# 启动 MySQL 8.0（自动初始化 5 张表）+ Redis Stack 7.4 + Kafka KRaft + Nginx 前端控制台
docker compose up -d --build
```

---

## 📂 工程模块结构

```text
aegis-llm-gateway/
├── gateway-common/          # OpenAI 兼容协议 DTO、全局异常体系与上下文常量
├── gateway-provider/        # 多厂商响应式 Adapter（OpenAI / DeepSeek / Qwen / Mock 统一适配）
├── gateway-core/            # WebFlux 核心网关（鉴权、滑动窗口脱敏、语义缓存、Lua 双桶限流、Resilience4j 容灾）
├── gateway-observability/   # 异步审计事件模型、10s 环形分桶直方图、R2DBC 批量落盘与 Kafka 生产/消费链路
├── gateway-admin/           # 租户/API Key 签发吊销/通道/路由动态 CRUD 与历史审计日志查询接口
├── gateway-mock-llm/        # 离线压测与混沌故障注入专用 Mock LLM 服务（支持动态调整 429 故障率）
├── gateway-dashboard/       # React 18 + TypeScript + Tailwind + Recharts 实时可观测与 Playground 控制台
├── benchmark/               # JDK 21 虚拟线程压测器与 k6 负载测试脚本
├── deploy/                  # Docker Compose 编排与 MySQL 初始化 Schema
└── docs/                    # 架构高清截图素材与原生演示视频录制指南
```
